package com.yt2txt.app.worker

import android.content.Context
import android.net.Uri
import com.yt2txt.app.asr.LanguageDetectResult
import com.yt2txt.app.asr.ModelAssetManager
import com.yt2txt.app.asr.TinyAsrCancelCallback
import com.yt2txt.app.asr.TinyAsrNative
import com.yt2txt.app.asr.TinyAsrTranscribeCallback
import com.yt2txt.app.asr.TinyAsrWord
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
import java.util.concurrent.atomic.AtomicBoolean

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
    private val geminiSettingsStore: GeminiSettingsStore
) {
    private val heavyJobMutex = Mutex()
    private var currentJob: Job? = null
    private val cancelFlag = AtomicBoolean(false)

    // Keeps decoded PCM file path & metadata in memory/temp for seamless manual language override
    private data class CachedDecodedPcm(
        val documentId: String,
        val pcmFile: File,
        val durationMs: Long,
        val initialOffsetMs: Long
    )
    @Volatile
    private var lastDecodedPcm: CachedDecodedPcm? = null

    private val _activeJob = MutableStateFlow(ActiveJobUiState())
    val activeJob: StateFlow<ActiveJobUiState> = _activeJob.asStateFlow()

    init {
        TranscriptionForegroundService.onCancelRequested = { cancelActiveJob() }
    }

    fun isBusy(): Boolean = currentJob?.isActive == true

    fun cancelActiveJob() {
        cancelFlag.set(true)
        val prev = _activeJob.value
        if (prev.isRunning) {
            _activeJob.value = prev.copy(
                stageLabel = "Скасування…",
                progress = null
            )
        }
        currentJob?.cancel()
        TranscriptionForegroundService.stop(context)
    }

    fun startTranscriptionFromFile(
        sourceUri: Uri?,
        localFilePath: String?,
        displayName: String,
        sourceType: DocumentSourceType,
        requestedLanguage: String,
        localMediaNote: String? = null,
        existingDocumentId: String? = null
    ): String {
        val docId = existingDocumentId ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val initialDoc = TranscriptDocumentEntity(
            id = docId,
            title = displayName,
            sourceType = sourceType.name,
            sourceUri = sourceUri?.toString(),
            localMediaPath = localFilePath,
            localMediaNote = localMediaNote,
            requestedLanguage = requestedLanguage,
            status = DocumentStatus.PREPARING.name,
            stageMessage = "Підготовка аудіо…",
            createdAtMs = now,
            updatedAtMs = now
        )
        launchSingleHeavyJob(docId, displayName) {
            repository.upsertDocument(initialDoc)
            runDecodeAndTranscribe(initialDoc, forceLanguage = requestedLanguage)
        }
        return docId
    }

    fun startTranscriptionFromUrl(
        url: String,
        isYouTube: Boolean,
        requestedLanguage: String,
        existingDocumentId: String? = null
    ): String {
        val docId = existingDocumentId ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val cleanUrl = url.trimEnd('/')
        val initialTitle = if (isYouTube) "YouTube" else cleanUrl.substringAfterLast('/').ifBlank { "Медіа за посиланням" }
        val initialDoc = TranscriptDocumentEntity(
            id = docId,
            title = initialTitle,
            sourceType = if (isYouTube) DocumentSourceType.YOUTUBE.name else DocumentSourceType.URL.name,
            sourceUrl = url,
            requestedLanguage = requestedLanguage,
            status = DocumentStatus.DOWNLOADING.name,
            stageMessage = "Завантаження…",
            createdAtMs = now,
            updatedAtMs = now
        )
        launchSingleHeavyJob(docId, initialTitle) {
            repository.upsertDocument(initialDoc)
            updateStage(docId, initialTitle, "Завантаження…", null, DocumentStatus.DOWNLOADING)

            val downloaded = urlDownloadManager.downloadMedia(
                rawUrl = url,
                targetDir = mediaSourceManager.privateMediaDir(),
                onStageDetail = { detail ->
                    appScope.launch(Dispatchers.IO) {
                        updateStage(docId, initialTitle, detail, null, DocumentStatus.DOWNLOADING)
                    }
                },
                onProgress = { p ->
                    val label = if (p != null) "Завантаження ${(p * 100).toInt()}%" else "Завантаження…"
                    pushProgressUi(docId, initialTitle, label, p)
                }
            )

            val updatedDoc = initialDoc.copy(
                title = downloaded.title,
                localMediaPath = downloaded.file.absolutePath,
                localMediaNote = "Завантажену аудіодоріжку збережено у приватному каталозі для прослуховування. Її можна видалити окремо від тексту.",
                durationMs = (downloaded.durationSec ?: 0L) * 1000L,
                updatedAtMs = System.currentTimeMillis()
            )
            repository.upsertDocument(updatedDoc)
            runDecodeAndTranscribe(updatedDoc, forceLanguage = requestedLanguage)
        }
        return docId
    }

    /**
     * Sequentially downloads and transcribes a batch of URLs (one heavy task at a time).
     * Creates all queued entries in Room immediately so progress is visible in «Записи».
     * If a single URL fails, marks it FAILED and continues processing remaining items.
     * On user cancellation, cancels the active item and marks remaining queued items CANCELLED.
     */
    fun startBatchTranscriptionFromUrls(
        items: List<UrlValidationResult.Valid>,
        requestedLanguage: String
    ): List<String> {
        if (items.isEmpty()) return emptyList()
        if (items.size == 1) {
            val single = items.first()
            return listOf(
                startTranscriptionFromUrl(
                    url = single.normalizedUrl,
                    isYouTube = single.isYouTube,
                    requestedLanguage = requestedLanguage
                )
            )
        }

        val baseTime = System.currentTimeMillis()
        val total = items.size
        val plannedDocs = items.mapIndexed { idx, item ->
            val docId = UUID.randomUUID().toString()
            val title = if (item.isYouTube) {
                "YouTube (${idx + 1}/$total)"
            } else {
                item.normalizedUrl.trimEnd('/').substringAfterLast('/').ifBlank { "Медіа ${idx + 1}/$total" }
            }
            TranscriptDocumentEntity(
                id = docId,
                title = title,
                sourceType = if (item.isYouTube) DocumentSourceType.YOUTUBE.name else DocumentSourceType.URL.name,
                sourceUrl = item.normalizedUrl,
                requestedLanguage = requestedLanguage,
                status = if (idx == 0) DocumentStatus.DOWNLOADING.name else DocumentStatus.PREPARING.name,
                stageMessage = if (idx == 0) "[1/$total] Завантаження…" else "У черзі (${idx + 1} із $total)",
                // Stagger timestamps slightly so newest-first order preserves batch order cleanly
                createdAtMs = baseTime + (total - idx),
                updatedAtMs = baseTime
            )
        }

        val firstDoc = plannedDocs.first()
        launchSingleHeavyJob(firstDoc.id, "Пакет: $total посилань") {
            for (d in plannedDocs) {
                repository.upsertDocument(d)
            }

            var currentIndex = 0
            try {
                for (i in plannedDocs.indices) {
                    currentIndex = i
                    if (cancelFlag.get()) throw CancellationException("Скасовано користувачем")
                    val doc = plannedDocs[i]
                    val prefix = "[${i + 1}/$total] "
                    try {
                        updateStage(doc.id, doc.title, "${prefix}Завантаження…", null, DocumentStatus.DOWNLOADING)
                        val downloaded = urlDownloadManager.downloadMedia(
                            rawUrl = doc.sourceUrl.orEmpty(),
                            targetDir = mediaSourceManager.privateMediaDir(),
                            onStageDetail = { detail ->
                                appScope.launch(Dispatchers.IO) {
                                    updateStage(doc.id, doc.title, "$prefix$detail", null, DocumentStatus.DOWNLOADING)
                                }
                            },
                            onProgress = { p ->
                                val label = if (p != null) "${prefix}Завантаження ${(p * 100).toInt()}%" else "${prefix}Завантаження…"
                                pushProgressUi(doc.id, doc.title, label, p)
                            }
                        )
                        val updatedDoc = doc.copy(
                            title = downloaded.title,
                            localMediaPath = downloaded.file.absolutePath,
                            localMediaNote = "Завантажену аудіодоріжку збережено у приватному каталозі для прослуховування. Її можна видалити окремо від тексту.",
                            durationMs = (downloaded.durationSec ?: 0L) * 1000L,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        repository.upsertDocument(updatedDoc)
                        runDecodeAndTranscribe(updatedDoc, forceLanguage = requestedLanguage)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        // Single item failure does not stop remaining batch URLs
                        val msg = t.message?.takeIf { it.isNotBlank() } ?: "Помилка обробки посилання."
                        val latest = repository.getDocument(doc.id) ?: doc
                        repository.upsertDocument(
                            latest.copy(
                                status = DocumentStatus.FAILED.name,
                                stageMessage = null,
                                errorMessage = msg,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                }
            } catch (ce: CancellationException) {
                withContext(NonCancellable) {
                    val now = System.currentTimeMillis()
                    for (j in currentIndex until plannedDocs.size) {
                        val remaining = repository.getDocument(plannedDocs[j].id) ?: continue
                        val hasCues = repository.getCues(remaining.id).isNotEmpty()
                        if (!hasCues && remaining.status != DocumentStatus.FAILED.name && remaining.status != DocumentStatus.READY.name) {
                            repository.upsertDocument(
                                remaining.copy(
                                    status = DocumentStatus.CANCELLED.name,
                                    stageMessage = null,
                                    errorMessage = "Пакетну обробку скасовано користувачем.",
                                    updatedAtMs = now
                                )
                            )
                        }
                    }
                }
                throw ce
            }
        }
        return plannedDocs.map { it.id }
    }

    /**
     * Retries a failed URL document with an edited/corrected URL in place (no duplicate record).
     */
    fun retryWithUpdatedUrl(documentId: String, newUrl: String, isYouTube: Boolean) {
        appScope.launch(Dispatchers.IO) {
            val doc = repository.getDocument(documentId) ?: return@launch
            startTranscriptionFromUrl(
                url = newUrl,
                isYouTube = isYouTube,
                requestedLanguage = doc.requestedLanguage,
                existingDocumentId = doc.id
            )
        }
    }

    /**
     * Retries a failed document or continues after manual language selection without re-downloading.
     */
    fun retryOrSelectLanguage(documentId: String, manualLanguage: String? = null) {
        appScope.launch(Dispatchers.IO) {
            val doc = repository.getDocument(documentId) ?: return@launch
            val lang = manualLanguage ?: doc.requestedLanguage

            val hasLocalOrUri = !doc.localMediaPath.isNullOrBlank() && File(doc.localMediaPath).isFile ||
                !doc.sourceUri.isNullOrBlank()

            if (!hasLocalOrUri && !doc.sourceUrl.isNullOrBlank()) {
                startTranscriptionFromUrl(
                    url = doc.sourceUrl,
                    isYouTube = doc.sourceType == DocumentSourceType.YOUTUBE.name,
                    requestedLanguage = lang,
                    existingDocumentId = doc.id
                )
            } else {
                launchSingleHeavyJob(doc.id, doc.title) {
                    val updated = doc.copy(
                        requestedLanguage = lang,
                        errorMessage = null,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    repository.upsertDocument(updated)
                    runDecodeAndTranscribe(updated, forceLanguage = lang)
                }
            }
        }
    }

    fun startGeminiOperation(
        documentId: String,
        operation: GeminiOperation,
        model: GeminiModelInfo,
        dataSharingConsentGiven: Boolean
    ) {
        appScope.launch(Dispatchers.IO) {
            val doc = repository.getDocument(documentId) ?: return@launch
            val cues = repository.getCues(documentId)
            val apiKey = geminiSettingsStore.getApiKey()
            if (apiKey.isNullOrBlank()) {
                _activeJob.value = ActiveJobUiState(
                    documentId = doc.id,
                    title = doc.title,
                    isRunning = false,
                    canRetry = true,
                    errorMessage = "API-ключ Gemini не налаштовано."
                )
                return@launch
            }

            launchSingleHeavyJob(doc.id, doc.title) {
                val actionLabel = when (operation) {
                    GeminiOperation.TRANSLATE_UK -> "Переклад українською…"
                    GeminiOperation.PROOFREAD -> "Виправлення тексту…"
                    GeminiOperation.SUMMARY -> "Створення конспекту…"
                }
                updateStage(doc.id, doc.title, actionLabel, null, DocumentStatus.TRANSLATING)
                if (operation == GeminiOperation.TRANSLATE_UK) {
                    repository.upsertDocument(
                        doc.copy(
                            status = DocumentStatus.TRANSLATING.name,
                            translationStatus = "IN_PROGRESS",
                            translationModel = model.name,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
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
                    store = progressStore
                )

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
                        dataSharingConsentGiven = dataSharingConsentGiven
                    ),
                    onProgress = { done, total ->
                        val verb = when (operation) {
                            GeminiOperation.TRANSLATE_UK -> "Переклад"
                            GeminiOperation.PROOFREAD -> "Виправлення"
                            GeminiOperation.SUMMARY -> "Конспект"
                        }
                        val label = "$verb $done із $total"
                        val frac = if (total > 0) done.toFloat() / total.toFloat() else null
                        pushProgressUi(doc.id, doc.title, label, frac)
                    }
                )

                val latestDoc = repository.getDocument(doc.id) ?: doc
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
                                translationModel = model.name,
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
                        repository.upsertDocument(updated)
                        _activeJob.value = ActiveJobUiState(documentId = doc.id, title = doc.title, isRunning = false)
                    }
                    is GeminiRunResult.CompletedSummary -> {
                        repository.upsertDocument(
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

                        repository.upsertDocument(
                            latestDoc.copy(
                                status = DocumentStatus.READY.name,
                                stageMessage = null,
                                translationStatus = partialState,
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
        }
    }

    private suspend fun runDecodeAndTranscribe(
        doc: TranscriptDocumentEntity,
        forceLanguage: String
    ) {
        val workDir = mediaSourceManager.newTaskWorkDir(doc.id)
        var keepWorkDirForManualLang = false

        try {
            val cached = lastDecodedPcm?.takeIf { it.documentId == doc.id && it.pcmFile.isFile && it.pcmFile.length() > 0L }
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

                val decoded = audioDecoder.decodeToPcm16k(
                    sourceUri = uri,
                    sourceFile = localFile,
                    outputPcmFile = outPcm,
                    onProgress = { p ->
                        val label = if (p != null) "Підготовка аудіо ${(p * 100).toInt()}%" else "Підготовка аудіо…"
                        pushProgressUi(doc.id, doc.title, label, p)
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
                        override fun isCancelled(): Boolean = cancelFlag.get()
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
                            repository.upsertDocument(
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
            updateStage(doc.id, doc.title, "Розпізнано 00:00 з $totalFormatted", 0f, DocumentStatus.TRANSCRIBING)

            val collectedWords = mutableListOf<TinyAsrWord>()
            val asrResult = TinyAsrNative.transcribeFile(
                asrModelPath = models.asrModelFile.absolutePath,
                vadModelPath = models.vadModelFile.absolutePath,
                pcmPath = pcmFile.absolutePath,
                languageCode = resolvedLang,
                beam = 4,
                threads = 0,
                callback = object : TinyAsrTranscribeCallback {
                    override fun isCancelled(): Boolean = cancelFlag.get()

                    override fun onWordsJson(wordsJsonArray: String) {
                        val parsed = TranscriptSegmenter.parseWordChunkJson(wordsJsonArray)
                        if (parsed.isNotEmpty()) {
                            collectedWords.addAll(parsed)
                        }
                    }

                    override fun onProgress(decodedSec: Float, totalSec: Float) {
                        val decodedMs = (decodedSec * 1000f).toLong().coerceAtMost(durationMs)
                        val frac = if (totalSec > 0f) (decodedSec / totalSec).coerceIn(0f, 1f) else null
                        val stage = if (durationMs > 0L) {
                            "Розпізнано ${TranscriptSegmenter.formatDisplayTime(decodedMs)} з $totalFormatted"
                        } else {
                            "Розпізнавання…"
                        }
                        pushProgressUi(doc.id, doc.title, stage, frac)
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

    private fun launchSingleHeavyJob(
        docId: String,
        title: String,
        block: suspend () -> Unit
    ) {
        if (currentJob?.isActive == true) {
            _activeJob.value = _activeJob.value.copy(
                errorMessage = "Одночасно може виконуватися лише одна задача. Дочекайтеся завершення або скасуйте поточну."
            )
            return
        }
        cancelFlag.set(false)
        currentJob = appScope.launch(Dispatchers.IO) {
            if (!heavyJobMutex.tryLock()) return@launch
            try {
                _activeJob.value = ActiveJobUiState(
                    documentId = docId,
                    title = title,
                    stageLabel = "Підготовка…",
                    progress = null,
                    isRunning = true
                )
                block()
            } catch (_: CancellationException) {
                withContext(NonCancellable) {
                    val existing = repository.getDocument(docId)
                    if (existing != null) {
                        val hasCues = repository.getCues(docId).isNotEmpty()
                        repository.upsertDocument(
                            existing.copy(
                                status = if (hasCues) DocumentStatus.READY.name else DocumentStatus.CANCELLED.name,
                                stageMessage = null,
                                translationStatus = if (existing.translationStatus == "IN_PROGRESS") "PARTIAL" else existing.translationStatus,
                                errorMessage = "Задачу скасовано користувачем.",
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                    _activeJob.value = ActiveJobUiState(
                        documentId = docId,
                        title = title,
                        isRunning = false,
                        canRetry = true,
                        errorMessage = "Задачу скасовано."
                    )
                }
            } catch (t: Throwable) {
                withContext(NonCancellable) {
                    val msg = t.message?.takeIf { it.isNotBlank() } ?: "Невідома помилка обробки."
                    val existing = repository.getDocument(docId)
                    if (existing != null) {
                        val hasCues = repository.getCues(docId).isNotEmpty()
                        repository.upsertDocument(
                            existing.copy(
                                status = if (hasCues) DocumentStatus.READY.name else DocumentStatus.FAILED.name,
                                stageMessage = null,
                                translationStatus = if (existing.translationStatus == "IN_PROGRESS") "PARTIAL" else existing.translationStatus,
                                errorMessage = msg,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                    _activeJob.value = ActiveJobUiState(
                        documentId = docId,
                        title = title,
                        isRunning = false,
                        canRetry = true,
                        errorMessage = msg
                    )
                }
            } finally {
                TranscriptionForegroundService.stop(context)
                heavyJobMutex.unlock()
            }
        }
    }

    private suspend fun updateStage(
        docId: String,
        title: String,
        label: String,
        progress: Float?,
        status: DocumentStatus
    ) {
        pushProgressUi(docId, title, label, progress)
        val existing = repository.getDocument(docId)
        if (existing != null) {
            repository.upsertDocument(
                existing.copy(
                    status = status.name,
                    stageMessage = label,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    private fun pushProgressUi(docId: String, title: String, label: String, progress: Float?) {
        if (cancelFlag.get()) return
        _activeJob.value = ActiveJobUiState(
            documentId = docId,
            title = title,
            stageLabel = label,
            progress = progress,
            isRunning = true
        )
        TranscriptionForegroundService.startOrUpdate(context, docId, title, label, progress)
    }
}
