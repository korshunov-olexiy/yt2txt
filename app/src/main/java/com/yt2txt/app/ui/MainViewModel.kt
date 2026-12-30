package com.yt2txt.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yt2txt.app.Yt2TxtApplication
import com.yt2txt.app.asr.TranscriptCue
import com.yt2txt.app.asr.TranscriptSegmenter
import com.yt2txt.app.data.ImportedMediaSource
import com.yt2txt.app.data.db.DocumentSourceType
import com.yt2txt.app.data.db.DocumentStatus
import com.yt2txt.app.data.db.TranscriptDocumentEntity
import com.yt2txt.app.gemini.CachedGeminiModels
import com.yt2txt.app.gemini.CatalogValidationResult
import com.yt2txt.app.gemini.GeminiModelInfo
import com.yt2txt.app.gemini.GeminiOperation
import com.yt2txt.app.network.UrlValidationResult
import com.yt2txt.app.network.UrlValidator
import com.yt2txt.app.network.YtDlpUpdateChannel
import com.yt2txt.app.service.AudioRecordingService
import com.yt2txt.app.service.RecordingPhase
import com.yt2txt.app.service.RecordingState
import com.yt2txt.app.ui.theme.FoldableLayoutMode
import com.yt2txt.app.ui.theme.ThemePreference
import com.yt2txt.app.worker.ActiveJobUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class DetailDestination {
    EMPTY,
    PREPARE_VOICE,
    PREPARE_FILE,
    PREPARE_URL,
    DOCUMENT,
    SETTINGS_GEMINI
}

data class PrepareFileDraft(
    val source: ImportedMediaSource? = null,
    val selectedLanguage: String = "auto",
    val isImporting: Boolean = false,
    val error: String? = null
)

data class PrepareUrlDraft(
    val inputText: String = "",
    val validUrls: List<UrlValidationResult.Valid> = emptyList(),
    val lineErrors: List<String> = emptyList(),
    val fromShareIntent: Boolean = false,
    val selectedLanguage: String = "auto",
    val validationError: String? = null
)

data class YtDlpUiState(
    val version: String? = null,
    val channel: YtDlpUpdateChannel = YtDlpUpdateChannel.STABLE,
    val isLoadingVersion: Boolean = false,
    val isUpdating: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

data class GeminiSettingsUiState(
    val hasKey: Boolean = false,
    val keyInput: String = "",
    val models: List<GeminiModelInfo> = emptyList(),
    val isFromCache: Boolean = false,
    val updatedAtMs: Long? = null,
    val selectedModelName: String? = null,
    val searchQuery: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val catalogVerifiedAt: String = "",
    val catalogValidUntil: String = "",
    val catalogIsStale: Boolean = false,
    val freeTierConfirmedInSession: Boolean = false,
    val dataConsentAccepted: Boolean = false,
    val returnDocumentId: String? = null
)

data class ExportPayload(
    val suggestedFileName: String,
    val mimeType: String,
    val content: String
)

sealed class UiEvent {
    data class ShowSnackbar(val message: String) : UiEvent()
    data class RequestExportFile(val payload: ExportPayload) : UiEvent()
    data class SharePlainText(val subject: String, val text: String) : UiEvent()
}

data class PendingGeminiConsent(
    val documentId: String,
    val operation: GeminiOperation,
    val model: GeminiModelInfo
)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as Yt2TxtApplication
    private val repository = app.repository
    private val mediaSourceManager = app.mediaSourceManager
    private val orchestrator = app.jobOrchestrator
    private val geminiStore = app.geminiSettingsStore
    private val geminiApi = app.geminiApiClient
    private val geminiCatalog = app.geminiCatalog
    private val ytDlpAdapter = app.ytDlpAdapter

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()

    private val _destination = MutableStateFlow(DetailDestination.EMPTY)
    val destination: StateFlow<DetailDestination> = _destination.asStateFlow()

    private val _selectedDocumentId = MutableStateFlow<String?>(null)
    val selectedDocumentId: StateFlow<String?> = _selectedDocumentId.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _matchingDocIds = MutableStateFlow<Set<String>?>(null)

    private val _voiceLanguage = MutableStateFlow("auto")
    val voiceLanguage: StateFlow<String> = _voiceLanguage.asStateFlow()

    private val _prepareFile = MutableStateFlow(PrepareFileDraft())
    val prepareFile: StateFlow<PrepareFileDraft> = _prepareFile.asStateFlow()

    private val _prepareUrl = MutableStateFlow(PrepareUrlDraft())
    val prepareUrl: StateFlow<PrepareUrlDraft> = _prepareUrl.asStateFlow()

    private val _pendingGeminiConsent = MutableStateFlow<PendingGeminiConsent?>(null)
    val pendingGeminiConsent: StateFlow<PendingGeminiConsent?> = _pendingGeminiConsent.asStateFlow()

    private val _layoutMode = MutableStateFlow(
        runCatching { FoldableLayoutMode.valueOf(geminiStore.getLayoutMode()) }.getOrDefault(FoldableLayoutMode.AUTO)
    )
    val layoutMode: StateFlow<FoldableLayoutMode> = _layoutMode.asStateFlow()

    private val _themePreference = MutableStateFlow(
        runCatching { ThemePreference.valueOf(geminiStore.getThemeMode()) }.getOrDefault(ThemePreference.SYSTEM)
    )
    val themePreference: StateFlow<ThemePreference> = _themePreference.asStateFlow()

    private val _geminiSettings = MutableStateFlow(loadInitialGeminiSettings())
    val geminiSettings: StateFlow<GeminiSettingsUiState> = _geminiSettings.asStateFlow()

    private val _ytDlpState = MutableStateFlow(
        YtDlpUiState(
            channel = runCatching { YtDlpUpdateChannel.valueOf(geminiStore.getYtDlpChannel()) }
                .getOrDefault(YtDlpUpdateChannel.STABLE)
        )
    )
    val ytDlpState: StateFlow<YtDlpUiState> = _ytDlpState.asStateFlow()

    val activeJob: StateFlow<ActiveJobUiState> = orchestrator.activeJob
    val recordingState: StateFlow<RecordingState> = AudioRecordingService.state

    val documents: StateFlow<List<TranscriptDocumentEntity>> = combine(
        repository.observeAllDocuments(),
        _searchQuery,
        _matchingDocIds
    ) { all, query, matchedIds ->
        if (query.isBlank()) all
        else {
            val q = query.trim().lowercase()
            all.filter { doc ->
                (matchedIds != null && doc.id in matchedIds) ||
                    doc.title.lowercase().contains(q) ||
                    doc.previewLine.lowercase().contains(q)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedDocument: StateFlow<TranscriptDocumentEntity?> = _selectedDocumentId
        .flatMapLatest { id -> if (id == null) flowOf(null) else repository.observeDocument(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val selectedCues: StateFlow<List<TranscriptCue>> = _selectedDocumentId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.observeCues(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedTranslationMap: StateFlow<Map<Int, String>> = selectedDocument
        .flatMapLatest { doc ->
            if (doc == null) flowOf(emptyMap())
            else repository.observeTranslationMap(doc.id, doc.textVersion, doc.translationModel)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val selectedProofreadMap: StateFlow<Map<Int, String>> = selectedDocument
        .flatMapLatest { doc ->
            if (doc == null) flowOf(emptyMap())
            else repository.observeProofreadMap(doc.id, doc.textVersion)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private var lastHandledIntentKey: String? = null
    private var lastProcessedRecordingPath: String? = null

    init {
        // Automatically start transcription once voice recording transitions to FINISHED
        viewModelScope.launch {
            recordingState.collect { rec ->
                if (rec.phase == RecordingPhase.FINISHED && !rec.outputFilePath.isNullOrBlank()) {
                    if (lastProcessedRecordingPath != rec.outputFilePath) {
                        lastProcessedRecordingPath = rec.outputFilePath
                        val file = File(rec.outputFilePath)
                        val title = "Голосовий запис (${TranscriptSegmenter.formatDisplayTime(rec.elapsedMs)})"
                        val docId = orchestrator.startTranscriptionFromFile(
                            sourceUri = null,
                            localFilePath = file.absolutePath,
                            displayName = title,
                            sourceType = DocumentSourceType.MICROPHONE,
                            requestedLanguage = _voiceLanguage.value,
                            localMediaNote = "Голосовий запис збережено у приватному каталозі застосунку для прослуховування."
                        )
                        AudioRecordingService.resetState()
                        openDocument(docId)
                    }
                }
            }
        }
    }

    private fun loadInitialGeminiSettings(): GeminiSettingsUiState {
        val cache = geminiStore.loadModelCache()
        val stale = geminiCatalog.isStale()
        val cachedModels = if (stale) emptyList() else cache?.models.orEmpty()
        val savedSelection = geminiStore.getSelectedModel()
        val validSelection = savedSelection?.takeIf { sel ->
            cachedModels.any { it.name == sel } && geminiCatalog.isAllowedFreeTierModel(sel)
        }
        return GeminiSettingsUiState(
            hasKey = geminiStore.hasApiKey(),
            models = cachedModels,
            isFromCache = cachedModels.isNotEmpty(),
            updatedAtMs = cache?.updatedAtMs,
            selectedModelName = validSelection,
            catalogVerifiedAt = geminiCatalog.verifiedAt,
            catalogValidUntil = geminiCatalog.validUntil,
            catalogIsStale = stale,
            freeTierConfirmedInSession = geminiStore.freeTierConfirmedInSession,
            dataConsentAccepted = geminiStore.isDataConsentAccepted()
        )
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
        viewModelScope.launch(Dispatchers.IO) {
            if (query.isBlank()) {
                _matchingDocIds.value = null
            } else {
                _matchingDocIds.value = repository.searchDocumentIds(query)
            }
        }
    }

    fun setLayoutMode(mode: FoldableLayoutMode) {
        _layoutMode.value = mode
        geminiStore.setLayoutMode(mode.name)
    }

    fun setThemePreference(pref: ThemePreference) {
        _themePreference.value = pref
        geminiStore.setThemeMode(pref.name)
    }

    fun openHome() {
        _destination.value = DetailDestination.EMPTY
    }

    fun openDocument(documentId: String) {
        _selectedDocumentId.value = documentId
        _destination.value = DetailDestination.DOCUMENT
    }

    fun openPrepareVoice() {
        _destination.value = DetailDestination.PREPARE_VOICE
    }

    fun openPrepareUrl(prefillText: String? = null, fromShare: Boolean = false) {
        if (prefillText != null) {
            val parsed = UrlValidator.parseBatchUrls(prefillText)
            val cleanText = if (parsed.validUrls.isNotEmpty()) {
                parsed.validUrls.joinToString("\n") { it.normalizedUrl }
            } else {
                prefillText.trim()
            }
            _prepareUrl.value = PrepareUrlDraft(
                inputText = cleanText,
                validUrls = parsed.validUrls,
                lineErrors = parsed.errors,
                fromShareIntent = fromShare,
                selectedLanguage = _prepareUrl.value.selectedLanguage,
                validationError = if (parsed.validUrls.isEmpty() && fromShare) "У поширеному тексті не знайдено коректного HTTPS-посилання." else null
            )
        }
        _destination.value = DetailDestination.PREPARE_URL
    }

    fun openGeminiSettings(returnToDocumentId: String? = null) {
        _geminiSettings.update { it.copy(returnDocumentId = returnToDocumentId) }
        _destination.value = DetailDestination.SETTINGS_GEMINI
        refreshYtDlpVersionIfNeeded()
    }

    fun refreshYtDlpVersionIfNeeded() {
        val cur = _ytDlpState.value
        if (cur.version != null || cur.isLoadingVersion || cur.isUpdating) return
        viewModelScope.launch {
            _ytDlpState.update { it.copy(isLoadingVersion = true, errorMessage = null) }
            try {
                val ver = ytDlpAdapter.getVersion()
                _ytDlpState.update { it.copy(version = ver ?: "вбудовано", isLoadingVersion = false) }
            } catch (e: Exception) {
                _ytDlpState.update {
                    it.copy(
                        isLoadingVersion = false,
                        errorMessage = e.message ?: "Не вдалося отримати версію yt-dlp."
                    )
                }
            }
        }
    }

    fun setYtDlpChannel(channel: YtDlpUpdateChannel) {
        geminiStore.setYtDlpChannel(channel.name)
        _ytDlpState.update { it.copy(channel = channel, statusMessage = null, errorMessage = null) }
    }

    fun updateYtDlp() {
        if (_ytDlpState.value.isUpdating) return
        val channel = _ytDlpState.value.channel
        viewModelScope.launch {
            _ytDlpState.update {
                it.copy(isUpdating = true, statusMessage = null, errorMessage = null)
            }
            try {
                val res = ytDlpAdapter.update(channel)
                _ytDlpState.update {
                    it.copy(
                        isUpdating = false,
                        version = res.version ?: it.version,
                        statusMessage = res.message,
                        errorMessage = null
                    )
                }
            } catch (e: Exception) {
                _ytDlpState.update {
                    it.copy(
                        isUpdating = false,
                        errorMessage = e.message ?: "Помилка оновлення yt-dlp."
                    )
                }
            }
        }
    }

    fun closeGeminiSettings() {
        val ret = _geminiSettings.value.returnDocumentId
        _geminiSettings.update { it.copy(returnDocumentId = null) }
        if (!ret.isNullOrBlank()) {
            openDocument(ret)
        } else if (_selectedDocumentId.value != null) {
            _destination.value = DetailDestination.DOCUMENT
        } else {
            _destination.value = DetailDestination.EMPTY
        }
    }

    fun setVoiceLanguage(lang: String) {
        _voiceLanguage.value = lang
    }

    fun startVoiceRecording() {
        if (orchestrator.isBusy()) {
            emitSnackbar("Зараз виконується інша задача розпізнавання. Завершіть або скасуйте її перед записом.")
            return
        }
        lastProcessedRecordingPath = null
        val file = mediaSourceManager.newRecordingFile()
        AudioRecordingService.start(app, file)
    }

    fun pauseVoiceRecording() = AudioRecordingService.pause(app)
    fun resumeVoiceRecording() = AudioRecordingService.resume(app)
    fun finishVoiceRecording() = AudioRecordingService.finish(app)
    fun cancelVoiceRecording() = AudioRecordingService.cancelRecording(app)

    fun onFilePicked(uri: Uri) {
        _destination.value = DetailDestination.PREPARE_FILE
        _prepareFile.value = PrepareFileDraft(isImporting = true, selectedLanguage = _prepareFile.value.selectedLanguage)
        viewModelScope.launch {
            try {
                val imported = mediaSourceManager.prepareLocalUri(uri)
                _prepareFile.update {
                    it.copy(source = imported, isImporting = false, error = null)
                }
            } catch (e: Exception) {
                _prepareFile.update {
                    it.copy(isImporting = false, error = e.message ?: "Не вдалося відкрити файл.")
                }
            }
        }
    }

    fun setFileLanguage(lang: String) {
        _prepareFile.update { it.copy(selectedLanguage = lang) }
    }

    fun startFileTranscription() {
        val draft = _prepareFile.value
        val src = draft.source ?: return
        if (orchestrator.isBusy()) {
            emitSnackbar("Одночасно виконується лише одна задача розпізнавання.")
            return
        }
        val docId = orchestrator.startTranscriptionFromFile(
            sourceUri = src.persistedUri?.let { Uri.parse(it) },
            localFilePath = src.localCopyPath,
            displayName = src.displayName,
            sourceType = DocumentSourceType.LOCAL_FILE,
            requestedLanguage = draft.selectedLanguage,
            localMediaNote = src.copiedReason
        )
        _prepareFile.value = PrepareFileDraft()
        openDocument(docId)
    }

    fun updateUrlInput(text: String) {
        val parsed = UrlValidator.parseBatchUrls(text)
        _prepareUrl.update {
            it.copy(
                inputText = text,
                validUrls = parsed.validUrls,
                lineErrors = parsed.errors,
                validationError = null
            )
        }
    }

    fun appendUrlFromClipboard(clipText: String) {
        val trimmed = clipText.trim()
        if (trimmed.isEmpty()) return
        val extracted = UrlValidator.extractAllUrls(trimmed)
        val toAppend = if (extracted.isNotEmpty()) extracted.joinToString("\n") else trimmed
        val current = _prepareUrl.value.inputText.trimEnd()
        val combined = if (current.isBlank()) toAppend else "$current\n$toAppend"
        updateUrlInput(combined)
    }

    fun clearUrlInput() {
        _prepareUrl.update {
            it.copy(
                inputText = "",
                validUrls = emptyList(),
                lineErrors = emptyList(),
                fromShareIntent = false,
                validationError = null
            )
        }
    }

    fun setUrlLanguage(lang: String) {
        _prepareUrl.update { it.copy(selectedLanguage = lang) }
    }

    fun startUrlTranscription() {
        val draft = _prepareUrl.value
        val parsed = UrlValidator.parseBatchUrls(draft.inputText)
        if (parsed.validUrls.isEmpty()) {
            val err = parsed.errors.firstOrNull() ?: "Введіть хоча б одне коректне HTTPS-посилання."
            _prepareUrl.update { it.copy(validationError = err, lineErrors = parsed.errors) }
            return
        }
        if (parsed.errors.isNotEmpty()) {
            _prepareUrl.update {
                it.copy(
                    validationError = "Виправте або видаліть некоректні рядки:\n${parsed.errors.take(3).joinToString("\n")}",
                    lineErrors = parsed.errors
                )
            }
            return
        }
        if (orchestrator.isBusy()) {
            emitSnackbar("Одночасно виконується лише одна задача розпізнавання.")
            return
        }

        val docIds = orchestrator.startBatchTranscriptionFromUrls(
            items = parsed.validUrls,
            requestedLanguage = draft.selectedLanguage
        )
        _prepareUrl.value = PrepareUrlDraft(selectedLanguage = draft.selectedLanguage)

        if (docIds.size == 1) {
            openDocument(docIds.first())
        } else if (docIds.size > 1) {
            emitSnackbar("Додано в чергу обробки: ${docIds.size} посилань.")
            openDocument(docIds.first())
        }
    }

    fun handleIncomingShare(intentKey: String, uri: Uri?, sharedText: String?) {
        if (intentKey == lastHandledIntentKey) return
        lastHandledIntentKey = intentKey
        if (uri != null) {
            onFilePicked(uri)
        } else if (!sharedText.isNullOrBlank()) {
            openPrepareUrl(prefillText = sharedText, fromShare = true)
        }
    }

    fun cancelActiveJob() = orchestrator.cancelActiveJob()

    fun retryDocument(documentId: String, manualLanguage: String? = null) {
        orchestrator.retryOrSelectLanguage(documentId, manualLanguage)
    }

    fun retryDocumentWithUrl(documentId: String, rawUrl: String) {
        val candidate = UrlValidator.extractFirstUrl(rawUrl) ?: rawUrl.trim()
        when (val res = UrlValidator.validateUrlSyntax(candidate)) {
            is UrlValidationResult.Invalid -> {
                emitSnackbar(res.reason)
            }
            is UrlValidationResult.Valid -> {
                if (orchestrator.isBusy()) {
                    emitSnackbar("Одночасно виконується лише одна задача розпізнавання.")
                    return
                }
                orchestrator.retryWithUpdatedUrl(
                    documentId = documentId,
                    newUrl = res.normalizedUrl,
                    isYouTube = res.isYouTube
                )
            }
        }
    }

    fun renameDocument(documentId: String, newTitle: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.renameDocument(documentId, newTitle)
        }
    }

    fun clearDocumentError(documentId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearDocumentError(documentId)
        }
    }

    fun deleteLocalMediaOnly(documentId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteLocalMediaCopyOnly(documentId)
            emitSnackbar("Локальну копію аудіо видалено. Текст збережено.")
        }
    }

    fun deleteDocument(documentId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (activeJob.value.isRunning && activeJob.value.documentId == documentId) {
                orchestrator.cancelActiveJob()
            }
            if (_selectedDocumentId.value == documentId) {
                _selectedDocumentId.value = null
                _destination.value = DetailDestination.EMPTY
            }
            repository.deleteDocumentCompletely(documentId)
            emitSnackbar("Запис видалено.")
        }
    }

    fun deleteDocuments(documentIds: Set<String>) {
        if (documentIds.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            if (activeJob.value.isRunning && activeJob.value.documentId in documentIds) {
                orchestrator.cancelActiveJob()
            }
            if (_selectedDocumentId.value in documentIds) {
                _selectedDocumentId.value = null
                _destination.value = DetailDestination.EMPTY
            }
            for (id in documentIds) {
                repository.deleteDocumentCompletely(id)
            }
            emitSnackbar("Видалено записів: ${documentIds.size}.")
        }
    }

    fun isPlayableMediaAvailable(doc: TranscriptDocumentEntity): Boolean {
        return mediaSourceManager.isPlayableSourceAvailable(doc.localMediaPath, doc.sourceUri)
    }

    // --- Export & Share ---

    fun exportDocument(
        doc: TranscriptDocumentEntity,
        cues: List<TranscriptCue>,
        translationMap: Map<Int, String>,
        format: String
    ) {
        val baseName = sanitizeFileName(doc.title)
        val payload = when (format) {
            "txt" -> ExportPayload("$baseName.txt", "text/plain", TranscriptSegmenter.exportTxt(cues))
            "srt" -> ExportPayload("$baseName.srt", "application/x-subrip", TranscriptSegmenter.exportSrt(cues))
            "json" -> ExportPayload(
                "$baseName.json",
                "application/json",
                TranscriptSegmenter.exportYt2TxtJson(doc.detectedLanguage ?: doc.requestedLanguage, cues)
            )
            "uk.txt" -> {
                val translatedCues = cues.map { it.copy(text = translationMap[it.segmentId] ?: it.text) }
                ExportPayload("$baseName.uk.txt", "text/plain", TranscriptSegmenter.exportTxt(translatedCues))
            }
            "uk.srt" -> {
                val translatedCues = cues.map { it.copy(text = translationMap[it.segmentId] ?: it.text) }
                ExportPayload("$baseName.uk.srt", "application/x-subrip", TranscriptSegmenter.exportSrt(translatedCues))
            }
            "summary.txt" -> ExportPayload(
                "$baseName.summary.txt",
                "text/plain",
                (doc.summaryText.orEmpty().trim() + "\n")
            )
            else -> return
        }
        viewModelScope.launch {
            _events.emit(UiEvent.RequestExportFile(payload))
        }
    }

    fun writeExportToUri(uri: Uri, content: String) {
        viewModelScope.launch {
            try {
                mediaSourceManager.writeUtf8ToUri(uri, content)
                emitSnackbar("Файл успішно збережено.")
            } catch (e: Exception) {
                emitSnackbar("Помилка збереження: ${e.message}")
            }
        }
    }

    fun shareText(title: String, text: String) {
        viewModelScope.launch {
            _events.emit(UiEvent.SharePlainText(title, text))
        }
    }

    // --- Gemini Settings & Actions ---

    fun updateGeminiKeyInput(value: String) {
        _geminiSettings.update { it.copy(keyInput = value, errorMessage = null, infoMessage = null) }
    }

    fun updateGeminiModelSearch(query: String) {
        _geminiSettings.update { it.copy(searchQuery = query) }
    }

    fun verifyKeyAndRefreshModels(useEnteredKey: Boolean) {
        viewModelScope.launch {
            val entered = _geminiSettings.value.keyInput.trim()
            val keyToUse = if (useEnteredKey && entered.isNotEmpty()) {
                entered
            } else {
                geminiStore.getApiKey().orEmpty()
            }

            if (keyToUse.isBlank()) {
                _geminiSettings.update { it.copy(errorMessage = "Введіть API-ключ Gemini.") }
                return@launch
            }

            _geminiSettings.update { it.copy(isLoading = true, errorMessage = null, infoMessage = null) }

            try {
                val rawModels = geminiApi.listAllModels(keyToUse)
                when (val validated = geminiCatalog.filterLiveModels(rawModels)) {
                    is CatalogValidationResult.StaleCatalog -> {
                        _geminiSettings.update {
                            it.copy(
                                isLoading = false,
                                models = emptyList(),
                                selectedModelName = null,
                                catalogIsStale = true,
                                errorMessage = "Метадані тарифів Free Tier застаріли (чинні до ${validated.validUntil}). Генерацію заблоковано до оновлення метаданих."
                            )
                        }
                    }
                    is CatalogValidationResult.Valid -> {
                        if (useEnteredKey && entered.isNotEmpty()) {
                            geminiStore.saveApiKey(entered)
                        }
                        val now = System.currentTimeMillis()
                        val cache = CachedGeminiModels(
                            models = validated.eligibleModels,
                            updatedAtMs = now,
                            catalogVerifiedAt = validated.catalogVerifiedAt,
                            catalogValidUntil = validated.catalogValidUntil
                        )
                        geminiStore.saveModelCache(cache)

                        // Revalidate previously selected model; if missing, force re-selection!
                        val prevSelection = geminiStore.getSelectedModel()
                        val stillAvailable = prevSelection?.takeIf { sel ->
                            validated.eligibleModels.any { it.name == sel }
                        }
                        if (prevSelection != null && stillAvailable == null) {
                            geminiStore.saveSelectedModel(null)
                        }

                        val info = buildString {
                            append("Знайдено ${validated.eligibleModels.size} безкоштовних текстових моделей Gemini. ")
                            append("Виключено: ${validated.excludedNonTextCount} нетекстових, ${validated.excludedPaidOrUnknownCount} платних або непідтверджених.")
                            if (prevSelection != null && stillAvailable == null) {
                                append(" Попередньо обрана модель зникла зі списку — оберіть модель заново.")
                            }
                        }

                        _geminiSettings.update {
                            it.copy(
                                hasKey = geminiStore.hasApiKey(),
                                keyInput = "",
                                models = validated.eligibleModels,
                                isFromCache = false,
                                updatedAtMs = now,
                                selectedModelName = stillAvailable,
                                isLoading = false,
                                catalogIsStale = false,
                                freeTierConfirmedInSession = geminiStore.freeTierConfirmedInSession,
                                infoMessage = info,
                                errorMessage = if (validated.eligibleModels.isEmpty()) {
                                    "Для цього ключа не знайдено жодної текстової моделі з підтвердженим Free Tier."
                                } else null
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                // Never invent model names on error!
                _geminiSettings.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Не вдалося перевірити ключ або отримати список моделей."
                    )
                }
            }
        }
    }

    fun selectGeminiModel(modelName: String) {
        if (!geminiCatalog.isAllowedFreeTierModel(modelName)) {
            _geminiSettings.update { it.copy(errorMessage = "Ця модель не дозволена для режиму Free Tier.") }
            return
        }
        geminiStore.saveSelectedModel(modelName)
        _geminiSettings.update { it.copy(selectedModelName = modelName, errorMessage = null) }
    }

    fun setDataConsentAccepted(accepted: Boolean) {
        geminiStore.setDataConsentAccepted(accepted)
        _geminiSettings.update { it.copy(dataConsentAccepted = accepted) }
    }

    fun setFreeTierConfirmedInSession(confirmed: Boolean) {
        if (confirmed) {
            geminiStore.confirmFreeTierForSession()
        } else {
            geminiStore.revokeSessionConfirmation()
        }
        _geminiSettings.update { it.copy(freeTierConfirmedInSession = confirmed) }
    }

    fun deleteGeminiKey() {
        geminiStore.clearAllGeminiData()
        _geminiSettings.update {
            it.copy(
                hasKey = false,
                keyInput = "",
                models = emptyList(),
                isFromCache = false,
                updatedAtMs = null,
                selectedModelName = null,
                freeTierConfirmedInSession = false,
                dataConsentAccepted = false,
                errorMessage = null,
                infoMessage = "Ключ, кеш моделей, вибір і підтвердження тарифу видалено."
            )
        }
    }

    fun requestGeminiAction(doc: TranscriptDocumentEntity, operation: GeminiOperation) {
        if (operation == GeminiOperation.TRANSLATE_UK && doc.detectedLanguage.equals("uk", ignoreCase = true)) {
            emitSnackbar("Оригінал уже українською мовою — переклад не потрібен.")
            return
        }

        if (!geminiStore.hasApiKey()) {
            openGeminiSettings(returnToDocumentId = doc.id)
            emitSnackbar("Додайте API-ключ Gemini та оберіть модель — після цього ви повернетеся до цього документа.")
            return
        }

        val state = _geminiSettings.value
        if (state.catalogIsStale) {
            openGeminiSettings(returnToDocumentId = doc.id)
            emitSnackbar("Метадані тарифів Free Tier застаріли — генерацію заблоковано.")
            return
        }

        val selectedModel = state.models.firstOrNull { it.name == state.selectedModelName }
        if (selectedModel == null) {
            openGeminiSettings(returnToDocumentId = doc.id)
            emitSnackbar("Оберіть модель Gemini Free Tier у налаштуваннях.")
            return
        }

        // If user already accepted global data-sharing consent in Settings AND confirmed Free Tier in this session, run directly!
        if (state.dataConsentAccepted && state.freeTierConfirmedInSession) {
            orchestrator.startGeminiOperation(
                documentId = doc.id,
                operation = operation,
                model = selectedModel,
                dataSharingConsentGiven = true
            )
            return
        }

        // Otherwise prompt for the missing Free Tier / consent confirmation
        _pendingGeminiConsent.value = PendingGeminiConsent(
            documentId = doc.id,
            operation = operation,
            model = selectedModel
        )
    }

    fun dismissGeminiConsent() {
        _pendingGeminiConsent.value = null
    }

    fun confirmAndStartGemini(freeTierConfirmed: Boolean, dataConsentAccepted: Boolean) {
        val pending = _pendingGeminiConsent.value ?: return
        if (!freeTierConfirmed || !dataConsentAccepted) return

        geminiStore.confirmFreeTierForSession()
        geminiStore.setDataConsentAccepted(true)
        _geminiSettings.update {
            it.copy(
                freeTierConfirmedInSession = true,
                dataConsentAccepted = true
            )
        }
        _pendingGeminiConsent.value = null

        orchestrator.startGeminiOperation(
            documentId = pending.documentId,
            operation = pending.operation,
            model = pending.model,
            dataSharingConsentGiven = true
        )
    }

    private fun emitSnackbar(message: String) {
        viewModelScope.launch {
            _events.emit(UiEvent.ShowSnackbar(message))
        }
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
        return cleaned.take(60).ifBlank { "transcript" }
    }
}
