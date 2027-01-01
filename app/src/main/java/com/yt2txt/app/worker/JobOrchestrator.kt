package com.yt2txt.app.worker

import android.content.Context
import android.net.Uri
import com.yt2txt.app.asr.LanguageDetectResult
import com.yt2txt.app.asr.ModelAssetManager
import com.yt2txt.app.asr.TinyAsrCancelCallback
import com.yt2txt.app.asr.TinyAsrNative
import com.yt2txt.app.asr.TinyAsrTranscribeCallback
import com.yt2txt.app.asr.TranscriptionCheckpoint
import kotlin.math.roundToLong
import com.yt2txt.app.asr.TranscriptSegmenter
import com.yt2txt.app.audio.AudioDecoder
import com.yt2txt.app.data.MediaSourceManager
import com.yt2txt.app.data.TranscriptRepository
import com.yt2txt.app.data.db.DocumentSourceType
import com.yt2txt.app.data.db.DocumentStatus
import com.yt2txt.app.data.db.GeminiSegmentOutputEntity
import com.yt2txt.app.data.db.TranscriptDocumentEntity
import com.yt2txt.app.gemini.GeminiApiClient
import com.yt2txt.app.gemini.GeminiFreeTierCatalog
import com.yt2txt.app.gemini.GeminiModelInfo
import com.yt2txt.app.gemini.GeminiOperation
import com.yt2txt.app.gemini.GeminiProcessor
import com.yt2txt.app.gemini.GeminiProgressStore
import com.yt2txt.app.gemini.GeminiRunRequest
import com.yt2txt.app.gemini.GeminiRunResult
import com.yt2txt.app.gemini.GeminiSettingsStore
import com.yt2txt.app.network.UrlDownloadManager
import com.yt2txt.app.network.UrlValidationResult
import com.yt2txt.app.service.TranscriptionForegroundService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

data class ActiveJobUiState(
    val documentId: String? = null,
    val title: String = "",
    val stageLabel: String = "",
    val progress: Float? = null, // null = indeterminate
    val isRunning: Boolean = false,
    val canRetry: Boolean = false,
    val errorMessage: String? = null,
    val detectedUnsupportedLanguage: String? = null
)

sealed interface StartResult {
    data class Started(val ids: List<String>) : StartResult
    data class Rejected(val reason: String) : StartResult
}

class JobOrchestrator(
    private val context: Context,
    private val appScope: CoroutineScope,
    private val repository: TranscriptRepository,
    private val mediaSourceManager: MediaSourceManager,
    private val modelAssetManager: ModelAssetManager,
    private val audioDecoder: AudioDecoder,
    private val urlDownloadManager: UrlDownloadManager,
    private val geminiApiClient: GeminiApiClient,
    private val geminiCatalog: GeminiFreeTierCatalog,
    private val geminiSettingsStore: GeminiSettingsStore,
    private val awaitStartup: suspend () -> Unit = {}
) {
    private val changes = Mutex()
    private val guard = Any()
    private var currentJob: Job? = null
    private var currentId: String? = null
    private var geminiRunning = false
    @Volatile private var geminiRevision = 0L
    private var epoch = 0L
    private val removed = mutableSetOf<String>()

    private data class CachedDecodedPcm(
        val documentId: String,
        val pcmFile: File,
        val durationMs: Long,
        val initialOffsetMs: Long
    )
    @Volatile private var lastDecodedPcm: CachedDecodedPcm? = null

    private val _activeJob = MutableStateFlow(ActiveJobUiState())
    val activeJob: StateFlow<ActiveJobUiState> = _activeJob.asStateFlow()

    init {
        TranscriptionForegroundService.onCancelRequested = { cancelActiveJob() }
    }

    fun isBusy(): Boolean = synchronized(guard) { currentJob?.isCompleted == false }

    fun cancelActiveJob() = synchronized(guard) {
        currentJob?.takeIf { it.isActive }?.let {
            epoch++
            _activeJob.value = _activeJob.value.copy(stageLabel = "Скасування…", progress = null)
            it.cancel()
        }
        Unit
    }

    fun cancelGemini() = synchronized(guard) {
        geminiRevision++
        if (geminiRunning) cancelActiveJob()
    }

    suspend fun delete(id: String, mediaOnly: Boolean = false) = withContext(Dispatchers.IO) {
        changes.withLock {
            val waitFor = synchronized(guard) {
                if (!mediaOnly && currentJob?.isCompleted == false) removed.add(id)
                if (id == currentId) {
                    cancelActiveJob()
                    currentJob
                } else null
            }
            waitFor?.join()
            if (mediaOnly) repository.deleteLocalMediaCopyOnly(id)
            else repository.deleteDocumentCompletely(id)
        }
    }

    suspend fun startTranscriptionFromFile(
        sourceUri: Uri?, localFilePath: String?, displayName: String, sourceType: DocumentSourceType,
        requestedLanguage: String, localMediaNote: String? = null
    ): StartResult {
        val now = System.currentTimeMillis()
        val doc = TranscriptDocumentEntity(
            id = UUID.randomUUID().toString(), title = displayName, sourceType = sourceType.name,
            sourceUri = sourceUri?.toString(), localMediaPath = localFilePath, localMediaNote = localMediaNote,
            requestedLanguage = requestedLanguage, createdAtMs = now, updatedAtMs = now
        )
        return submit(listOf(doc.id), newDocs = listOf(doc)) { runDecodeAndTranscribe(it, requestedLanguage) }
    }

    suspend fun registerRecording(file: File, elapsedMs: Long, language: String): String {
        val now = System.currentTimeMillis()
        val recording = TranscriptDocumentEntity(
            id = UUID.randomUUID().toString(),
            title = "Голосовий запис (${TranscriptSegmenter.formatDisplayTime(elapsedMs)})",
            sourceType = DocumentSourceType.MICROPHONE.name, localMediaPath = file.absolutePath,
            requestedLanguage = language, durationMs = elapsedMs,
            status = DocumentStatus.RECORDED.name, createdAtMs = now, updatedAtMs = now,
            stageMessage = "Запис збережено. Можна розпочати розпізнавання."
        )
        repository.insertDocuments(listOf(recording))
        retryOrSelectLanguage(recording.id)
        return recording.id
    }

    suspend fun startBatchTranscriptionFromUrls(
        items: List<UrlValidationResult.Valid>,
        requestedLanguage: String,
        saveMediaToDownloads: Boolean = false
    ): StartResult {
        val now = System.currentTimeMillis()
        val total = items.size
        val docs = items.mapIndexed { i, item ->
            val title = if (item.isYouTube) {
                if (total == 1) "YouTube" else "YouTube (${i + 1}/$total)"
            } else item.normalizedUrl.trimEnd('/').substringAfterLast('/').ifBlank { "Медіа за посиланням" }
            TranscriptDocumentEntity(
                id = UUID.randomUUID().toString(), title = title,
                sourceType = if (item.isYouTube) DocumentSourceType.YOUTUBE.name else DocumentSourceType.URL.name,
                sourceUrl = item.normalizedUrl, requestedLanguage = requestedLanguage,
                stageMessage = "У черзі, ${i + 1} із $total", createdAtMs = now + total - i, updatedAtMs = now
            )
        }
        val titles = docs.associate { it.id to it.title }
        return submit(docs.map { it.id }, newDocs = docs) { doc ->
            downloadAndTranscribe(doc, titles[doc.id], saveMediaToDownloads = saveMediaToDownloads)
        }
    }

    private suspend fun downloadAndTranscribe(
        doc: TranscriptDocumentEntity,
        originalTitle: String? = null,
        saveMediaToDownloads: Boolean = false
    ) {
        updateStage(doc.id, doc.title, "Завантаження…", null, DocumentStatus.DOWNLOADING)
        val progress = progressSink(doc)
        val downloaded = urlDownloadManager.downloadMedia(
            rawUrl = checkNotNull(doc.sourceUrl), targetDir = mediaSourceManager.privateMediaDir(),
            onStageDetail = { progress(it, null) },
            onProgress = { p ->
                progress(if (p != null) "Завантаження ${(p * 100).toInt()}%" else "Завантаження…", p)
            },
            preferVideo = saveMediaToDownloads
        )
        var localNote = "Завантажену аудіодоріжку збережено для прослуховування."
        if (saveMediaToDownloads) {
            currentCoroutineContext().ensureActive()
            progress("Збереження у «Завантаження»…", null)
            localNote = try {
                val savedName = mediaSourceManager.saveMediaToPublicDownloads(
                    sourceFile = downloaded.file,
                    title = downloaded.title,
                    mimeType = downloaded.mimeType
                )
                "Медіа збережено у «Завантаження» ($savedName) та для прослуховування."
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                "Завантажено для прослуховування (не вдалося зберегти у «Завантаження»: ${e.message ?: e.javaClass.simpleName})."
            }
        }
        val updated = doc.copy(
            title = downloaded.title, localMediaPath = downloaded.file.absolutePath,
            status = DocumentStatus.DOWNLOADING.name, stageMessage = "Завантаження завершено.",
            localMediaNote = localNote,
            durationMs = (downloaded.durationSec ?: 0L) * 1000L, updatedAtMs = System.currentTimeMillis()
        )
        withContext(NonCancellable) {
            repository.updateDocument(updated, originalTitle)
            if (doc.localMediaPath != null && doc.localMediaPath != updated.localMediaPath) {
                mediaSourceManager.deletePrivateCopy(doc.localMediaPath)
            }
        }
        currentCoroutineContext().ensureActive()
        runDecodeAndTranscribe(repository.getDocument(doc.id) ?: return, doc.requestedLanguage)
    }

    suspend fun retryWithUpdatedUrl(documentId: String, newUrl: String, isYouTube: Boolean) =
        submit(listOf(documentId)) { doc ->
            if (lastDecodedPcm?.documentId == doc.id) lastDecodedPcm = null
            val updated = doc.copy(
                sourceUrl = newUrl,
                sourceType = if (isYouTube) DocumentSourceType.YOUTUBE.name else DocumentSourceType.URL.name
            )
            downloadAndTranscribe(updated)
        }

    suspend fun retryOrSelectLanguage(documentId: String, manualLanguage: String? = null) =
        submit(listOf(documentId)) { doc ->
            val updated = doc.copy(requestedLanguage = manualLanguage ?: doc.requestedLanguage)
            repository.updateDocument(updated)
            if (updated.localMediaPath?.let { File(it).isFile } != true &&
                updated.sourceUri.isNullOrBlank() && !updated.sourceUrl.isNullOrBlank()
            ) downloadAndTranscribe(updated)
            else runDecodeAndTranscribe(updated, updated.requestedLanguage)
        }

    suspend fun startGeminiOperation(
        documentId: String, operation: GeminiOperation, model: GeminiModelInfo,
        revision: Long = geminiRevision
    ): StartResult = submit(listOf(documentId), gemini = true) { doc ->
        if (revision != geminiRevision) throw CancellationException("Доступ Gemini відкликано.")
        val cues = repository.getCues(documentId)
        val apiKey = geminiSettingsStore.getApiKey()
        check(!apiKey.isNullOrBlank()) { "API-ключ Gemini не налаштовано." }
        val actionLabel = when (operation) {
            GeminiOperation.TRANSLATE_UK -> "Переклад українською…"
            GeminiOperation.PROOFREAD -> "Виправлення тексту…"
            GeminiOperation.SUMMARY -> "Створення конспекту…"
        }
        updateStage(doc.id, doc.title, actionLabel, null, DocumentStatus.TRANSLATING)
        if (operation == GeminiOperation.TRANSLATE_UK) {
            repository.updateDocument(
                doc.copy(
                    status = DocumentStatus.TRANSLATING.name,
                    translationStatus = "IN_PROGRESS",
                    translationModel = GeminiFreeTierCatalog.normalizeResourceName(model.name),
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }

        if (operation == GeminiOperation.PROOFREAD) {
            repository.updateDocument(doc.copy(status = DocumentStatus.TRANSLATING.name, proofreadStatus = "IN_PROGRESS"))
        }

        val progressStore = object : GeminiProgressStore {
            override suspend fun loadSavedSegments(
                documentId: String,
                textVersion: Int,
                operation: String,
                targetLang: String,
                modelName: String,
                promptVersion: Int
            ): Map<Int, String> {
                return repository.getSavedGeminiSegments(
                    documentId, textVersion, operation, targetLang, modelName, promptVersion
                )
            }

            override suspend fun saveBatchAtomically(outputs: List<GeminiSegmentOutputEntity>) {
                repository.saveGeminiSegmentsAtomically(outputs)
            }
        }

        val processor = GeminiProcessor(
            apiClient = geminiApiClient,
            catalog = geminiCatalog,
            store = progressStore,
            maySend = {
                revision == geminiRevision && geminiSettingsStore.isDataConsentAccepted() &&
                    geminiSettingsStore.freeTierConfirmedInSession && geminiSettingsStore.getApiKey() == apiKey
            }
        )

        val progress = progressSink(doc)
        val result = processor.run(
            apiKey = apiKey,
            request = GeminiRunRequest(
                documentId = doc.id,
                textVersion = doc.textVersion,
                sourceLanguage = doc.detectedLanguage ?: doc.requestedLanguage,
                operation = operation,
                model = model,
                cues = cues,
                freeTierConfirmedInSession = geminiSettingsStore.freeTierConfirmedInSession,
                dataSharingConsentGiven = geminiSettingsStore.isDataConsentAccepted()
            ),
            onProgress = { done, total ->
                val verb = when (operation) {
                    GeminiOperation.TRANSLATE_UK -> "Переклад"
                    GeminiOperation.PROOFREAD -> "Виправлення"
                    GeminiOperation.SUMMARY -> "Конспект"
                }
                val label = "$verb $done із $total"
                val frac = if (total > 0) done.toFloat() / total.toFloat() else null
                progress(label, frac)
            }
        )

        currentCoroutineContext().ensureActive()
        val latestDoc = repository.getDocument(doc.id) ?: return@submit
        when (result) {
            is GeminiRunResult.CompletedSegments -> {
                val updated = when (operation) {
                    GeminiOperation.TRANSLATE_UK -> latestDoc.copy(
                        status = DocumentStatus.READY.name,
                        stageMessage = null,
                        errorMessage = if (result.skippedRedundantTranslation) {
                            "Оригінал уже українською мовою — зайвий переклад пропущено."
                        } else null,
                        translationStatus = if (result.skippedRedundantTranslation) latestDoc.translationStatus else "COMPLETED",
                        translationModel = GeminiFreeTierCatalog.normalizeResourceName(model.name),
                        updatedAtMs = System.currentTimeMillis()
                    )
                    GeminiOperation.PROOFREAD -> latestDoc.copy(
                        status = DocumentStatus.READY.name,
                        stageMessage = null,
                        errorMessage = null,
                        proofreadStatus = "COMPLETED",
                        updatedAtMs = System.currentTimeMillis()
                    )
                    else -> latestDoc.copy(status = DocumentStatus.READY.name)
                }
                if (operation == GeminiOperation.PROOFREAD) {
                    repository.selectProofreadModel(updated, GeminiFreeTierCatalog.normalizeResourceName(model.name))
                } else repository.updateDocument(updated)
                _activeJob.value = ActiveJobUiState(documentId = doc.id, title = doc.title, isRunning = false)
            }
            is GeminiRunResult.CompletedSummary -> {
                repository.updateDocument(
                    latestDoc.copy(
                        status = DocumentStatus.READY.name,
                        stageMessage = null,
                        errorMessage = null,
                        summaryText = result.summaryText,
                        summaryModel = model.name,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                _activeJob.value = ActiveJobUiState(documentId = doc.id, title = doc.title, isRunning = false)
            }
            is GeminiRunResult.PartialFailure -> {
                val partialState = if (operation == GeminiOperation.TRANSLATE_UK) {
                    if (result.completedCount > 0) "PARTIAL" else "FAILED"
                } else latestDoc.translationStatus

                repository.updateDocument(
                    latestDoc.copy(
                        status = DocumentStatus.READY.name,
                        stageMessage = null,
                        translationStatus = partialState,
                        proofreadStatus = if (operation == GeminiOperation.PROOFREAD) {
                            if (result.completedCount > 0) "PARTIAL" else "FAILED"
                        } else latestDoc.proofreadStatus,
                        errorMessage = result.reason,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                _activeJob.value = ActiveJobUiState(
                    documentId = doc.id,
                    title = doc.title,
                    isRunning = false,
                    canRetry = true,
                    errorMessage = result.reason
                )
            }
        }
    }

    private suspend fun runDecodeAndTranscribe(
        doc: TranscriptDocumentEntity,
        forceLanguage: String
    ) {
        val owner = currentCoroutineContext()[Job]!!
        owner.ensureActive()
        val workDir = mediaSourceManager.newTaskWorkDir(doc.id)
        var keepWorkDirForManualLang = false

        try {
            val cached = lastDecodedPcm?.takeIf {
                it.documentId == doc.id && it.pcmFile.isFile && it.pcmFile.length() > 0L
            }
            val pcmFile: File
            val durationMs: Long
            val initialOffsetMs: Long

            if (cached != null) {
                pcmFile = cached.pcmFile
                durationMs = cached.durationMs
                initialOffsetMs = cached.initialOffsetMs
            } else {
                updateStage(doc.id, doc.title, "Підготовка аудіо…", null, DocumentStatus.DECODING)
                val localFile = doc.localMediaPath?.let { File(it) }?.takeIf { it.isFile }
                val uri = if (localFile == null) doc.sourceUri?.let { Uri.parse(it) } else null
                val outPcm = File(workDir, "audio_16k_mono.pcm")

                val decoding = progressSink(doc)
                val decoded = audioDecoder.decodeToPcm16k(
                    sourceUri = uri,
                    sourceFile = localFile,
                    outputPcmFile = outPcm,
                    onProgress = { p ->
                        val label = if (p != null) "Підготовка аудіо ${(p * 100).toInt()}%" else "Підготовка аудіо…"
                        decoding(label, p)
                    }
                )
                pcmFile = decoded.pcmFile
                durationMs = decoded.durationMs
                initialOffsetMs = decoded.initialAudioOffsetMs
                lastDecodedPcm = CachedDecodedPcm(doc.id, pcmFile, durationMs, initialOffsetMs)
            }

            updateStage(doc.id, doc.title, "Підготовка моделей TinyASR…", null, DocumentStatus.DETECTING_LANGUAGE)
            val models = modelAssetManager.ensureModelsPrepared()

            var resolvedLang = forceLanguage.lowercase()
            if (resolvedLang == "auto") {
                updateStage(doc.id, doc.title, "Визначення мови…", null, DocumentStatus.DETECTING_LANGUAGE)
                val detectResult = TinyAsrNative.detectLanguage(
                    lidModelPath = models.lidModelFile.absolutePath,
                    vadModelPath = models.vadModelFile.absolutePath,
                    pcmPath = pcmFile.absolutePath,
                    threads = 0,
                    cancelCallback = object : TinyAsrCancelCallback {
                        override fun isCancelled(): Boolean = !owner.isActive
                    }
                )
                when (detectResult) {
                    is LanguageDetectResult.Cancelled -> throw CancellationException("Скасовано користувачем")
                    is LanguageDetectResult.NoSpeech -> {
                        throw IllegalStateException("У записі не виявлено мовлення (повна тиша). Спробуйте вказати мову вручну або перевірте запис.")
                    }
                    is LanguageDetectResult.Error -> {
                        throw IllegalStateException("Помилка визначення мови: ${detectResult.message}")
                    }
                    is LanguageDetectResult.Detected -> {
                        resolvedLang = detectResult.languageCode
                        if (resolvedLang !in ModelAssetManager.SUPPORTED_LANGUAGES) {
                            keepWorkDirForManualLang = true
                            val msg = "Визначено мову «$resolvedLang», але вбудована модель TinyASR підтримує лише українську (uk), англійську (en) та російську (ru). Оберіть мову вручну без повторного завантаження."
                            repository.updateDocument(
                                doc.copy(
                                    detectedLanguage = resolvedLang,
                                    durationMs = durationMs,
                                    status = DocumentStatus.NEEDS_MANUAL_LANGUAGE.name,
                                    stageMessage = null,
                                    errorMessage = msg,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            )
                            _activeJob.value = ActiveJobUiState(
                                documentId = doc.id,
                                title = doc.title,
                                isRunning = false,
                                canRetry = true,
                                errorMessage = msg,
                                detectedUnsupportedLanguage = resolvedLang
                            )
                            return
                        }
                    }
                }
            }

            val totalFormatted = TranscriptSegmenter.formatDisplayTime(durationMs)
            val checkpoint = TranscriptionCheckpoint.open(mediaSourceManager.checkpointFile(doc.id), pcmFile, resolvedLang)
            val start = checkpoint.nextSample
            val offsetSec = start.toDouble() / 16000.0
            val current = TranscriptSegmenter.formatDisplayTime(start / 16)
            updateStage(doc.id, doc.title, "Розпізнано $current з $totalFormatted",
                (start / 16f / durationMs.coerceAtLeast(1)).coerceIn(0f, 1f), DocumentStatus.TRANSCRIBING)

            val transcription = progressSink(doc)
            val collectedWords = checkpoint.words
            val asrResult = TinyAsrNative.transcribeFile(
                asrModelPath = models.asrModelFile.absolutePath,
                vadModelPath = models.vadModelFile.absolutePath,
                pcmPath = pcmFile.absolutePath,
                languageCode = resolvedLang,
                startSample = start,
                beam = 4,
                threads = 0,
                callback = object : TinyAsrTranscribeCallback {
                    override fun isCancelled(): Boolean = !owner.isActive

                    override fun onWordsJson(wordsJsonArray: String) {
                        val parsed = TranscriptSegmenter.parseWordChunkJson(wordsJsonArray)
                        for (word in parsed) {
                            collectedWords.add(if (start == 0L) word else word.copy(
                                start = word.start + offsetSec, end = word.end + offsetSec
                            ))
                        }
                    }

                    override fun onProgress(decodedSec: Float, totalSec: Float) {
                        if (decodedSec < totalSec) checkpoint.commit((decodedSec.toDouble() * 16000).roundToLong())
                        val decodedMs = (decodedSec * 1000f).toLong().coerceAtMost(durationMs)
                        val frac = if (totalSec > 0f) (decodedSec / totalSec).coerceIn(0f, 1f) else null
                        val stage = if (durationMs > 0L) {
                            "Розпізнано ${TranscriptSegmenter.formatDisplayTime(decodedMs)} з $totalFormatted"
                        } else {
                            "Розпізнавання…"
                        }
                        transcription(stage, frac)
                    }
                }
            )

            when (asrResult) {
                is com.yt2txt.app.asr.TranscribeNativeResult.Cancelled -> throw CancellationException("Скасовано користувачем")
                is com.yt2txt.app.asr.TranscribeNativeResult.Error -> {
                    throw IllegalStateException("Збій TinyASR: ${asrResult.message}")
                }
                is com.yt2txt.app.asr.TranscribeNativeResult.Success -> {
                    val cues = TranscriptSegmenter.buildSegments(
                        words = collectedWords,
                        durationMs = durationMs,
                        initialOffsetMs = initialOffsetMs
                    )
                    repository.saveTranscriptAtomically(
                        doc = doc,
                        cues = cues,
                        detectedLanguage = resolvedLang,
                        durationMs = durationMs + initialOffsetMs
                    )
                    checkpoint.clear()
                    _activeJob.value = ActiveJobUiState(
                        documentId = doc.id,
                        title = doc.title,
                        isRunning = false
                    )
                }
            }
        } finally {
            if (!keepWorkDirForManualLang) {
                if (lastDecodedPcm?.documentId == doc.id) {
                    lastDecodedPcm = null
                }
                mediaSourceManager.cleanupTaskWorkDir(doc.id)
            }
        }
    }

    // One owner through cancellation cleanup. Admission and deletion are mutually exclusive.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal suspend fun submit(
        ids: List<String>,
        newDocs: List<TranscriptDocumentEntity> = emptyList(),
        gemini: Boolean = false,
        process: suspend (TranscriptDocumentEntity) -> Unit
    ): StartResult = withContext(Dispatchers.IO) {
        changes.withLock {
            if (ids.isEmpty()) return@withLock StartResult.Rejected("Черга порожня.")
            if (isBusy()) return@withLock StartResult.Rejected("Дочекайтеся завершення поточної операції.")
            try {
                awaitStartup()
                if (newDocs.isNotEmpty()) {
                    repository.insertDocuments(newDocs)
                } else {
                    val old = repository.getDocument(ids.first())
                        ?: return@withLock StartResult.Rejected("Запис уже видалено.")
                    repository.updateDocument(old.copy(
                        status = if (gemini) DocumentStatus.TRANSLATING.name else DocumentStatus.PREPARING.name,
                        stageMessage = "Підготовка…", errorMessage = null
                    ))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                return@withLock StartResult.Rejected(e.message ?: "Не вдалося підготувати запис.")
            }
            synchronized(guard) {
                removed.clear()
                currentId = ids.first()
                geminiRunning = gemini
                // Enter try/finally even if cancelled before the dispatcher picks up this job.
                currentJob = appScope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) {
                    try {
                        for (id in ids) {
                            currentCoroutineContext().ensureActive()
                            val claimed = synchronized(guard) {
                                if (id in removed) false else {
                                    currentId = id
                                    epoch++
                                    true
                                }
                            }
                            if (!claimed) continue
                            val doc = repository.getDocument(id) ?: continue
                            try {
                                currentCoroutineContext().ensureActive()
                                process(doc)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Exception) {
                                currentCoroutineContext().ensureActive()
                                val reason = e.message ?: "Помилка обробки."
                                repository.finishInterrupted(id, false, reason)
                                _activeJob.value = ActiveJobUiState(
                                    documentId = id, title = doc.title, canRetry = true, errorMessage = reason
                                )
                            } finally {
                                synchronized(guard) {
                                    epoch++
                                    currentId = null
                                }
                            }
                        }
                    } catch (e: Exception) {
                        val cancelled = e is CancellationException || !isActive
                        val reason = if (cancelled) "Обробку скасовано." else e.message ?: "Помилка обробки."
                        withContext(NonCancellable) {
                            for (id in ids) {
                                runCatching { repository.finishInterrupted(id, cancelled, reason) }
                            }
                        }
                    } finally {
                        synchronized(guard) {
                            epoch++
                            currentId = null
                            geminiRunning = false
                            _activeJob.value = _activeJob.value.copy(isRunning = false, progress = null)
                            TranscriptionForegroundService.stop(context)
                        }
                    }
                }
            }
            StartResult.Started(ids)
        }
    }

    internal suspend fun updateStage(
        docId: String, title: String, label: String, progress: Float?, status: DocumentStatus
    ) {
        currentCoroutineContext().ensureActive()
        val existing = repository.getDocument(docId)
            ?: throw CancellationException("Запис видалено.")
        repository.updateDocument(existing.copy(
            status = status.name, stageMessage = label, updatedAtMs = System.currentTimeMillis()
        ))
        synchronized(guard) {
            epoch++
            publish(epoch, docId, title, label, progress, true)
        }
    }

    private fun progressSink(doc: TranscriptDocumentEntity): (String, Float?) -> Unit {
        val stage = synchronized(guard) { epoch }
        return { message, value ->
            synchronized(guard) { publish(stage, doc.id, doc.title, message, value, false) }
        }
    }

    private fun publish(stage: Long, id: String, title: String, label: String, value: Float?, immediate: Boolean) {
        if (currentJob?.isActive != true || stage != epoch || currentId != id) return
        _activeJob.value = ActiveJobUiState(id, title, label, value, isRunning = true)
        TranscriptionForegroundService.startOrUpdate(context, id, title, label, value, immediate)
    }
}
