package com.yt2txt.app.ui

import android.app.Application
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yt2txt.app.Yt2TxtApplication
import com.yt2txt.app.asr.TranscriptSegmenter
import com.yt2txt.app.data.ImportedMediaSource
import com.yt2txt.app.data.db.DocumentSourceType
import com.yt2txt.app.data.db.TranscriptDocumentEntity
import com.yt2txt.app.gemini.CachedGeminiModels
import com.yt2txt.app.gemini.CatalogValidationResult
import com.yt2txt.app.gemini.GeminiModelInfo
import com.yt2txt.app.gemini.GeminiOperation
import com.yt2txt.app.network.AppReleaseInfo
import com.yt2txt.app.network.AppUpdateCheckResult
import com.yt2txt.app.network.UrlValidationResult
import com.yt2txt.app.network.UrlValidator
import com.yt2txt.app.network.YtDlpUpdateChannel
import com.yt2txt.app.service.AudioRecordingService
import com.yt2txt.app.service.RecordingPhase
import com.yt2txt.app.service.RecordingState
import com.yt2txt.app.ui.theme.ThemePreference
import com.yt2txt.app.worker.ActiveJobUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import android.content.ClipData
import android.content.ClipboardManager
import androidx.core.content.FileProvider
import androidx.lifecycle.SavedStateHandle
import com.yt2txt.app.data.DocumentSnapshot
import com.yt2txt.app.worker.StartResult
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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
    SETTINGS_GEMINI,
    ABOUT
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
    val saveMediaToDownloads: Boolean = false,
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

data class AppUpdateUiState(
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Float? = null,
    val availableRelease: AppReleaseInfo? = null,
    val downloadedApkPath: String? = null,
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

data class ExportFile(val suggestedFileName: String, val mimeType: String)

enum class OutputAction { SAVE, SHARE, COPY }

data class OutputRequest(val data: DocumentSnapshot, val format: String, val action: OutputAction) {
    val replacements: Map<Int, String>? get() = when (format.substringBefore('.')) {
        "uk" -> data.translation
        "proofread" -> data.proofread
        else -> null
    }

    fun render(): String {
        if (format == "summary.txt") return data.document.summaryText.orEmpty().trim() + "\n"
        val map = replacements
        val cues = if (map == null) data.cues else data.cues.map { it.copy(text = map[it.segmentId] ?: it.text) }
        return when (format.substringAfterLast('.')) {
            "srt" -> TranscriptSegmenter.exportSrt(cues)
            "json" -> TranscriptSegmenter.exportYt2TxtJson(
                data.document.detectedLanguage ?: data.document.requestedLanguage, cues
            )
            else -> TranscriptSegmenter.exportTxt(cues)
        }
    }
}

sealed class UiEvent {
    data class ShowSnackbar(val message: String) : UiEvent()
    data class RequestExportFile(val file: ExportFile) : UiEvent()
    data class SharePlainText(val subject: String, val text: String?, val stream: Uri?) : UiEvent()
    data class InstallApk(val apkUri: Uri) : UiEvent()
}

data class PendingGeminiConsent(
    val documentId: String,
    val operation: GeminiOperation,
    val model: GeminiModelInfo
)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application, private val savedState: SavedStateHandle) : AndroidViewModel(application) {

    private val app = application as Yt2TxtApplication
    private val repository = app.repository
    private val mediaSourceManager = app.mediaSourceManager
    private val orchestrator = app.jobOrchestrator
    private val geminiStore = app.geminiSettingsStore
    private val geminiApi = app.geminiApiClient
    private val geminiCatalog = app.geminiCatalog
    private val ytDlpAdapter = app.ytDlpAdapter
    private val appUpdateManager = app.appUpdateManager

    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private val _destination = MutableStateFlow(DetailDestination.EMPTY)
    val destination: StateFlow<DetailDestination> = _destination.asStateFlow()

    private val _selectedDocumentId = MutableStateFlow<String?>(null)
    val selectedDocumentId: StateFlow<String?> = _selectedDocumentId.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private var importJob: Job? = null
    private var importGeneration = 0L
    private var launchingFile: ImportedMediaSource? = null
    private var keyCheck: Job? = null
    private var appUpdateJob: Job? = null
    private val _partial = MutableStateFlow<OutputRequest?>(null)
    val partial = _partial.asStateFlow()

    private val _voiceLanguage = MutableStateFlow("auto")
    val voiceLanguage: StateFlow<String> = _voiceLanguage.asStateFlow()

    private val _prepareFile = MutableStateFlow(PrepareFileDraft())
    val prepareFile: StateFlow<PrepareFileDraft> = _prepareFile.asStateFlow()

    private val _prepareUrl = MutableStateFlow(PrepareUrlDraft())
    val prepareUrl: StateFlow<PrepareUrlDraft> = _prepareUrl.asStateFlow()

    private val _pendingGeminiConsent = MutableStateFlow<PendingGeminiConsent?>(null)
    val pendingGeminiConsent: StateFlow<PendingGeminiConsent?> = _pendingGeminiConsent.asStateFlow()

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

    private val _appUpdateState = MutableStateFlow(AppUpdateUiState())
    val appUpdateState: StateFlow<AppUpdateUiState> = _appUpdateState.asStateFlow()

    val activeJob: StateFlow<ActiveJobUiState> = orchestrator.activeJob
    val recordingState: StateFlow<RecordingState> = AudioRecordingService.state

    val documents = _searchQuery.flatMapLatest { query ->
        val all = repository.observeAllDocuments()
        if (query.isBlank()) all else {
            delay(250)
            combine(all, repository.searchDocumentIds(query)) { docs, matches ->
                val ids = matches.toHashSet()
                docs.filter { it.id in ids }
            }
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val snapshot: StateFlow<DocumentSnapshot?> = _selectedDocumentId
        .flatMapLatest { id ->
            if (id == null) flowOf(null)
            else repository.observeSnapshot(id).onStart { emit(null) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    init {
        viewModelScope.launch {
            recordingState.collect { rec ->
                if (rec.phase == RecordingPhase.FINISHED && rec.documentId != null) {
                    if (_destination.value == DetailDestination.PREPARE_VOICE) openDocument(rec.documentId)
                    else emitSnackbar("Голосовий запис збережено в розділі «Записи».")
                    AudioRecordingService.resetState()
                }
            }
        }
    }

    private fun launchOperation(operation: suspend () -> StartResult) {
        viewModelScope.launch {
            val result = operation()
            if (result is StartResult.Rejected) emitSnackbar(result.reason)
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
        _searchQuery.value = query.take(4096)
    }

    fun setThemePreference(pref: ThemePreference) {
        _themePreference.value = pref
        geminiStore.setThemeMode(pref.name)
    }

    private fun leaveDraft() {
        if (_destination.value == DetailDestination.PREPARE_FILE) cancelImport()
        if (_destination.value == DetailDestination.SETTINGS_GEMINI) cancelKeyEdit()
        _partial.value = null
    }

    fun openHome() {
        leaveDraft()
        _selectedDocumentId.value = null
        _destination.value = DetailDestination.EMPTY
    }

    fun openAbout() {
        leaveDraft()
        _destination.value = DetailDestination.ABOUT
    }

    fun closeAbout() = openHome()

    fun checkForAppUpdate() {
        val cur = _appUpdateState.value
        if (cur.isChecking || cur.isDownloading) return
        appUpdateJob?.cancel()
        appUpdateJob = viewModelScope.launch {
            _appUpdateState.update {
                it.copy(
                    isChecking = true,
                    statusMessage = null,
                    errorMessage = null
                )
            }
            try {
                val installedVersion = try {
                    app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "1.0.0"
                } catch (_: Exception) {
                    "1.0.0"
                }
                when (val result = appUpdateManager.checkForUpdate(installedVersion)) {
                    is AppUpdateCheckResult.UpToDate -> {
                        _appUpdateState.value = AppUpdateUiState(
                            statusMessage = "Встановлено актуальну версію (v${result.currentVersion})."
                        )
                    }
                    is AppUpdateCheckResult.UpdateAvailable -> {
                        _appUpdateState.value = AppUpdateUiState(
                            availableRelease = result.release,
                            statusMessage = "Доступна нова версія ${result.release.tagName}."
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _appUpdateState.update {
                    it.copy(
                        isChecking = false,
                        errorMessage = e.message ?: "Не вдалося перевірити оновлення."
                    )
                }
            }
        }
    }

    fun downloadAndInstallAppUpdate() {
        val cur = _appUpdateState.value
        val release = cur.availableRelease ?: return
        if (cur.isDownloading) return

        val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            app.packageManager.canRequestPackageInstalls()

        appUpdateJob?.cancel()
        appUpdateJob = viewModelScope.launch {
            if (!canInstall) {
                emitSnackbar("Дозвіл на встановлення з невідомих джерел не надано. Завантажую оновлення у «Завантаження»…")
            }
            _appUpdateState.update {
                it.copy(
                    isDownloading = true,
                    downloadProgress = 0f,
                    downloadedApkPath = null,
                    statusMessage = if (canInstall) {
                        "Завантаження ${release.tagName}…"
                    } else {
                        "Дозвіл на встановлення не надано — завантаження ${release.tagName} у «Завантаження»…"
                    },
                    errorMessage = null
                )
            }
            try {
                val updatesDir = File(app.cacheDir, "updates")
                val apkFile = appUpdateManager.downloadAndVerifyApk(
                    release = release,
                    updatesDir = updatesDir,
                    onProgress = { p ->
                        _appUpdateState.update { it.copy(downloadProgress = p) }
                    }
                )
                if (canInstall) {
                    val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", apkFile)
                    _appUpdateState.update {
                        it.copy(
                            isDownloading = false,
                            downloadProgress = 1f,
                            downloadedApkPath = apkFile.absolutePath,
                            statusMessage = "Оновлення ${release.tagName} завантажено й перевірено (SHA-256).",
                            errorMessage = null
                        )
                    }
                    _events.trySend(UiEvent.InstallApk(uri))
                } else {
                    val savedName = try {
                        appUpdateManager.saveApkToPublicDownloads(app, apkFile, release.apkAssetName)
                    } finally {
                        apkFile.delete()
                    }
                    val msg = "Дозвіл на встановлення не надано. Файл $savedName успішно завантажено у каталог «Завантаження» (SHA-256 перевірено). Надайте дозвіл у Налаштуваннях або встановіть файл вручну."
                    _appUpdateState.update {
                        it.copy(
                            isDownloading = false,
                            downloadProgress = 1f,
                            downloadedApkPath = null,
                            statusMessage = msg,
                            errorMessage = null
                        )
                    }
                    emitSnackbar("Оновлення $savedName збережено в «Завантаження».")
                }
            } catch (ce: CancellationException) {
                _appUpdateState.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = null,
                        statusMessage = "Завантаження оновлення скасовано."
                    )
                }
                throw ce
            } catch (e: Exception) {
                val errMsg = e.message ?: "Помилка завантаження оновлення."
                _appUpdateState.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = null,
                        errorMessage = errMsg
                    )
                }
                emitSnackbar(errMsg)
            }
        }
    }

    fun installDownloadedAppUpdate() {
        val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            app.packageManager.canRequestPackageInstalls()
        if (!canInstall) {
            emitSnackbar("Дозвіл на встановлення з невідомих джерел не надано. Надайте його в Налаштуваннях.")
            return
        }
        val path = _appUpdateState.value.downloadedApkPath ?: return
        val file = File(path)
        if (!file.isFile) {
            _appUpdateState.update {
                it.copy(
                    downloadedApkPath = null,
                    errorMessage = "Файл оновлення більше недоступний. Завантажте його ще раз."
                )
            }
            return
        }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        _events.trySend(UiEvent.InstallApk(uri))
    }

    fun cancelAppUpdateDownload() {
        appUpdateJob?.cancel()
    }

    fun openDocument(documentId: String) {
        leaveDraft()
        _selectedDocumentId.value = documentId
        _destination.value = DetailDestination.DOCUMENT
    }

    fun openPrepareVoice() {
        leaveDraft()
        _destination.value = DetailDestination.PREPARE_VOICE
    }

    fun openPrepareUrl(prefillText: String? = null, fromShare: Boolean = false) {
        leaveDraft()
        if (prefillText != null) {
            val urls = UrlValidator.extractAllUrls(prefillText)
            val cleanText = if (fromShare && urls.isNotEmpty()) urls.joinToString("\n") else prefillText.trim()
            val parsed = UrlValidator.parseBatchUrls(cleanText)
            _prepareUrl.value = PrepareUrlDraft(
                inputText = cleanText,
                validUrls = parsed.validUrls,
                lineErrors = parsed.errors,
                fromShareIntent = fromShare,
                selectedLanguage = _prepareUrl.value.selectedLanguage,
                saveMediaToDownloads = _prepareUrl.value.saveMediaToDownloads,
                validationError = if (parsed.validUrls.isEmpty() && fromShare) "У поширеному тексті не знайдено коректного HTTPS-посилання." else null
            )
        }
        _destination.value = DetailDestination.PREPARE_URL
    }

    fun openGeminiSettings(returnToDocumentId: String? = null) {
        leaveDraft()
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
        if (!ret.isNullOrBlank()) openDocument(ret) else openHome()
    }

    fun setVoiceLanguage(lang: String) {
        _voiceLanguage.value = lang
    }

    fun startVoiceRecording() {
        if (recordingState.value.phase in setOf(RecordingPhase.RECORDING, RecordingPhase.PAUSED)) return
        AudioRecordingService.start(app, mediaSourceManager.newRecordingFile(), _voiceLanguage.value)
    }

    fun pauseVoiceRecording() = AudioRecordingService.pause(app)
    fun resumeVoiceRecording() = AudioRecordingService.resume(app)
    fun finishVoiceRecording() = AudioRecordingService.finish(app)
    fun cancelVoiceRecording() = AudioRecordingService.cancelRecording(app)

    private fun cancelImport() {
        importGeneration++
        importJob?.cancel()
        val src = _prepareFile.value.source
        _prepareFile.value = PrepareFileDraft(selectedLanguage = _prepareFile.value.selectedLanguage)
        if (src != null && src !== launchingFile) {
            app.appScope.launch(Dispatchers.IO) { repository.discardImport(src) }
        }
    }

    override fun onCleared() {
        cancelImport()
        super.onCleared()
    }

    fun onFilePicked(uri: Uri) {
        leaveDraft()
        val generation = ++importGeneration
        _destination.value = DetailDestination.PREPARE_FILE
        _prepareFile.value = PrepareFileDraft(isImporting = true, selectedLanguage = _prepareFile.value.selectedLanguage)
        importJob = viewModelScope.launch(Dispatchers.IO) {
            var staged: ImportedMediaSource? = null
            try {
                val imported = mediaSourceManager.prepareLocalUri(uri)
                staged = imported
                withContext(Dispatchers.Main.immediate) {
                    if (generation == importGeneration) {
                        _prepareFile.update { it.copy(source = imported, isImporting = false) }
                        staged = null
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    if (generation == importGeneration) _prepareFile.update {
                        it.copy(isImporting = false, error = e.message ?: "Не вдалося відкрити файл.")
                    }
                }
            } finally {
                withContext(NonCancellable) { staged?.let { repository.discardImport(it) } }
            }
        }
    }

    fun setFileLanguage(lang: String) {
        _prepareFile.update { it.copy(selectedLanguage = lang) }
    }

    fun startFileTranscription() {
        val draft = _prepareFile.value
        val src = draft.source ?: return
        if (launchingFile != null) return
        launchingFile = src
        val generation = importGeneration
        app.appScope.launch(Dispatchers.Main.immediate) {
            try {
                val result = orchestrator.startTranscriptionFromFile(
                    sourceUri = src.persistedUri?.let { Uri.parse(it) }, localFilePath = src.localCopyPath,
                    displayName = src.displayName, sourceType = DocumentSourceType.LOCAL_FILE,
                    requestedLanguage = draft.selectedLanguage, localMediaNote = src.copiedReason
                )
                if (result is StartResult.Rejected) {
                    if (generation != importGeneration) withContext(Dispatchers.IO) { repository.discardImport(src) }
                    else emitSnackbar(result.reason)
                } else if (result is StartResult.Started) {
                    if (generation == importGeneration) {
                        _prepareFile.value = PrepareFileDraft()
                        openDocument(result.ids.first())
                    }
                    if (src.persistedUri != null) withContext(Dispatchers.IO) { repository.discardImport(src) }
                }
            } finally {
                launchingFile = null
            }
        }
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

    fun setUrlSaveToDownloads(enabled: Boolean) {
        _prepareUrl.update { it.copy(saveMediaToDownloads = enabled) }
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

        viewModelScope.launch {
            when (
                val result = orchestrator.startBatchTranscriptionFromUrls(
                    items = parsed.validUrls,
                    requestedLanguage = draft.selectedLanguage,
                    saveMediaToDownloads = draft.saveMediaToDownloads
                )
            ) {
                is StartResult.Rejected -> emitSnackbar(result.reason)
                is StartResult.Started -> {
                    if (_prepareUrl.value == draft) {
                        _prepareUrl.value = PrepareUrlDraft(
                            selectedLanguage = draft.selectedLanguage,
                            saveMediaToDownloads = draft.saveMediaToDownloads
                        )
                        if (_destination.value == DetailDestination.PREPARE_URL) openDocument(result.ids.first())
                    }
                    if (result.ids.size > 1) emitSnackbar("Посилань у черзі: ${result.ids.size}.")
                }
            }
        }
    }

    fun handleIncomingShare(uri: Uri?, sharedText: String?) {
        if (uri != null) {
            onFilePicked(uri)
        } else if (!sharedText.isNullOrBlank()) {
            openPrepareUrl(prefillText = sharedText, fromShare = true)
        }
    }

    fun cancelActiveJob() = orchestrator.cancelActiveJob()

    fun retryDocument(documentId: String, manualLanguage: String? = null) {
        launchOperation { orchestrator.retryOrSelectLanguage(documentId, manualLanguage) }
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
                launchOperation { orchestrator.retryWithUpdatedUrl(documentId, res.normalizedUrl, res.isYouTube) }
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
        viewModelScope.launch {
            try {
                orchestrator.delete(documentId, mediaOnly = true)
                emitSnackbar("Локальну копію аудіо видалено. Текст збережено.")
            } catch (e: Exception) {
                emitSnackbar(e.message ?: "Не вдалося видалити файл.")
            }
        }
    }

    fun deleteDocument(documentId: String) = deleteDocuments(setOf(documentId))

    fun deleteDocuments(documentIds: Set<String>) {
        viewModelScope.launch {
            var deleted = 0
            for (id in documentIds) {
                try {
                    orchestrator.delete(id)
                    deleted++
                    if (_selectedDocumentId.value == id) openHome()
                } catch (e: Exception) {
                    emitSnackbar(e.message ?: "Не вдалося видалити запис.")
                }
            }
            if (deleted > 0) emitSnackbar("Видалено записів: $deleted.")
        }
    }

    fun requestOutput(data: DocumentSnapshot, format: String, action: OutputAction) {
        if (data.document.id != _selectedDocumentId.value) return
        val request = OutputRequest(data, format, action)
        val ready = request.replacements?.size
        if (ready != null && ready < data.cues.size) _partial.value = request
        else deliver(request)
    }

    fun resolvePartial(confirmed: Boolean) {
        val pending = _partial.value ?: return
        _partial.value = null
        if (confirmed && pending.data.document.id == _selectedDocumentId.value) deliver(pending)
    }

    private fun deliver(request: OutputRequest) {
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.Default) { request.render() }
                val title = request.data.document.title
                val format = request.format
                when (request.action) {
                    OutputAction.SAVE -> {
                        if (savedState.contains("exportPath")) return@launch
                        val mime = when (format.substringAfterLast('.')) {
                            "srt" -> "application/x-subrip"
                            "json" -> "application/json"
                            else -> "text/plain"
                        }
                        val file = withContext(Dispatchers.IO) {
                            File.createTempFile("export-", ".tmp", app.cacheDir).apply { writeText(text) }
                        }
                        if (savedState.contains("exportPath")) {
                            withContext(Dispatchers.IO) { file.delete() }
                            return@launch
                        }
                        savedState["exportPath"] = file.absolutePath
                        _events.send(UiEvent.RequestExportFile(ExportFile("${sanitizeFileName(title)}.$format", mime)))
                    }
                    OutputAction.COPY, OutputAction.SHARE -> {
                        val stream = if (text.length > 100_000) withContext(Dispatchers.IO) {
                            val dir = File(app.cacheDir, "shared").apply { mkdirs() }
                            dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000L }
                                ?.forEach { it.delete() }
                            val file = File(dir, "${UUID.randomUUID()}.txt").apply { writeText(text) }
                            FileProvider.getUriForFile(app, "${app.packageName}.files", file)
                        } else null
                        if (request.action == OutputAction.COPY) {
                            val clip = if (stream == null) ClipData.newPlainText(title, text)
                                else ClipData.newUri(app.contentResolver, title, stream)
                            app.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                            if (stream != null) emitSnackbar("Довгий текст скопійовано як TXT-файл.")
                        } else {
                            _events.send(UiEvent.SharePlainText(title, if (stream == null) text else null, stream))
                        }
                    }
                }
            } catch (e: Exception) {
                emitSnackbar("Не вдалося підготувати текст: ${e.message}")
            }
        }
    }

    fun finishExport(uri: Uri?) {
        val path = savedState.remove<String>("exportPath") ?: return
        app.appScope.launch(Dispatchers.IO) {
            val file = File(path)
            try {
                if (uri != null) {
                    file.inputStream().use { input ->
                        val output = app.contentResolver.openOutputStream(uri, "wt") ?: error("Немає доступу до файлу.")
                        output.use { input.copyTo(it, 65536) }
                    }
                    emitSnackbar("Файл збережено.")
                }
            } catch (e: Exception) {
                emitSnackbar("Помилка збереження: ${e.message}")
            } finally {
                file.delete()
            }
        }
    }

    fun updateGeminiKeyInput(value: String) {
        _geminiSettings.update { it.copy(keyInput = value, errorMessage = null, infoMessage = null) }
    }

    fun updateGeminiModelSearch(query: String) {
        _geminiSettings.update { it.copy(searchQuery = query) }
    }

    fun cancelKeyEdit() {
        keyCheck?.cancel()
        _geminiSettings.update { it.copy(keyInput = "", isLoading = false, errorMessage = null) }
    }

    private fun revokeGeneration() {
        dismissGeminiConsent()
        orchestrator.cancelGemini()
    }

    fun verifyKeyAndRefreshModels(useEnteredKey: Boolean) {
        keyCheck?.cancel()
        keyCheck = viewModelScope.launch {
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
                ensureActive()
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
                            if (validated.eligibleModels.isEmpty()) {
                                _geminiSettings.update { it.copy(isLoading = false,
                                    errorMessage = "Для цього ключа немає доступних моделей Free Tier.") }
                                return@launch
                            }
                            revokeGeneration()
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
                if (e is CancellationException) throw e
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
        if (!accepted) revokeGeneration()
        geminiStore.setDataConsentAccepted(accepted)
        _geminiSettings.update { it.copy(dataConsentAccepted = accepted) }
    }

    fun setFreeTierConfirmedInSession(confirmed: Boolean) {
        if (confirmed) {
            geminiStore.confirmFreeTierForSession()
        } else {
            revokeGeneration()
            geminiStore.revokeSessionConfirmation()
        }
        _geminiSettings.update { it.copy(freeTierConfirmedInSession = confirmed) }
    }

    fun deleteGeminiKey() {
        cancelKeyEdit()
        revokeGeneration()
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
            launchOperation { orchestrator.startGeminiOperation(doc.id, operation, selectedModel) }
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

        launchOperation {
            orchestrator.startGeminiOperation(pending.documentId, pending.operation, pending.model)
        }
    }

    private fun emitSnackbar(message: String) {
        viewModelScope.launch {
            _events.send(UiEvent.ShowSnackbar(message))
        }
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
        return cleaned.take(60).ifBlank { "transcript" }
    }
}
