package com.yt2txt.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.yt2txt.app.ui.DetailDestination
import com.yt2txt.app.ui.ExportPayload
import com.yt2txt.app.ui.MainViewModel
import com.yt2txt.app.ui.UiEvent
import com.yt2txt.app.ui.screens.DocumentControlsLeftPane
import com.yt2txt.app.ui.screens.DocumentDetailScreen
import com.yt2txt.app.ui.screens.DocumentViewState
import com.yt2txt.app.ui.screens.GeminiConsentDialog
import com.yt2txt.app.ui.screens.HomeListPane
import com.yt2txt.app.ui.screens.PrepareFileScreen
import com.yt2txt.app.ui.screens.PrepareUrlScreen
import com.yt2txt.app.ui.screens.PrepareVoiceScreen
import com.yt2txt.app.ui.screens.SettingsScreen
import com.yt2txt.app.ui.screens.rememberDocumentViewState
import com.yt2txt.app.ui.theme.FoldableLayoutMode
import com.yt2txt.app.ui.theme.Yt2TxtTheme
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        val windowInfoFlow = WindowInfoTracker.getOrCreate(this)
            .windowLayoutInfo(this)
            .map { info ->
                info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
            }

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val foldingFeature by windowInfoFlow.collectAsStateWithLifecycle(initialValue = null)
            val themePref by viewModel.themePreference.collectAsStateWithLifecycle()

            Yt2TxtTheme(themePreference = themePref) {
                Yt2TxtAppRoot(
                    viewModel = viewModel,
                    widthSizeClass = windowSizeClass.widthSizeClass,
                    foldingFeature = foldingFeature
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_SEND) return
        val mime = intent.type.orEmpty()
        val extraText = intent.getStringExtra(Intent.EXTRA_TEXT)
        val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        val key = "${intent.action}|$mime|${streamUri?.toString()}|${extraText?.hashCode()}"
        viewModel.handleIncomingShare(intentKey = key, uri = streamUri, sharedText = extraText)
    }
}

@Composable
private fun Yt2TxtAppRoot(
    viewModel: MainViewModel,
    widthSizeClass: WindowWidthSizeClass,
    foldingFeature: FoldingFeature?
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val documents by viewModel.documents.collectAsStateWithLifecycle()
    val destination by viewModel.destination.collectAsStateWithLifecycle()
    val selectedDocId by viewModel.selectedDocumentId.collectAsStateWithLifecycle()
    val selectedDoc by viewModel.selectedDocument.collectAsStateWithLifecycle()
    val selectedCues by viewModel.selectedCues.collectAsStateWithLifecycle()
    val translationMap by viewModel.selectedTranslationMap.collectAsStateWithLifecycle()
    val proofreadMap by viewModel.selectedProofreadMap.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val activeJob by viewModel.activeJob.collectAsStateWithLifecycle()
    val recordingState by viewModel.recordingState.collectAsStateWithLifecycle()
    val voiceLang by viewModel.voiceLanguage.collectAsStateWithLifecycle()
    val prepareFile by viewModel.prepareFile.collectAsStateWithLifecycle()
    val prepareUrl by viewModel.prepareUrl.collectAsStateWithLifecycle()
    val geminiSettings by viewModel.geminiSettings.collectAsStateWithLifecycle()
    val ytDlpState by viewModel.ytDlpState.collectAsStateWithLifecycle()
    val pendingConsent by viewModel.pendingGeminiConsent.collectAsStateWithLifecycle()
    val layoutMode by viewModel.layoutMode.collectAsStateWithLifecycle()
    val themePref by viewModel.themePreference.collectAsStateWithLifecycle()

    var pendingExport by remember { mutableStateOf<ExportPayload?>(null) }
    var micDeniedMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.onFilePicked(uri)
        }
    }

    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val payload = pendingExport
        pendingExport = null
        if (uri != null && payload != null) {
            viewModel.writeExportToUri(uri, payload.content)
        }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            micDeniedMessage = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            viewModel.startVoiceRecording()
        } else {
            micDeniedMessage = "Дозвіл на мікрофон не надано. Ви все одно можете розпізнавати локальні файли або посилання."
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { ev ->
            when (ev) {
                is UiEvent.ShowSnackbar -> snackbarHostState.showSnackbar(ev.message)
                is UiEvent.RequestExportFile -> {
                    pendingExport = ev.payload
                    createDocLauncher.launch(ev.payload.suggestedFileName)
                }
                is UiEvent.SharePlainText -> {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, ev.subject)
                        putExtra(Intent.EXTRA_TEXT, ev.text)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Поділитися розшифровкою"))
                }
            }
        }
    }

    // Pixel Fold 2023 adaptive dual-pane detection (inner unfolded display / Medium+Expanded or vertical hinge)
    val hardwareSupportsDualPane = widthSizeClass == WindowWidthSizeClass.Expanded ||
        widthSizeClass == WindowWidthSizeClass.Medium ||
        (foldingFeature != null && foldingFeature.orientation == FoldingFeature.Orientation.VERTICAL)

    val useDualPane = when (layoutMode) {
        FoldableLayoutMode.AUTO -> hardwareSupportsDualPane
        FoldableLayoutMode.COMPACT_SINGLE -> false
        FoldableLayoutMode.FOLD_DUAL_PANE -> true
    }

    val documentViewState = rememberDocumentViewState(selectedDocId)
    // On unfolded Pixel Fold, when viewing a ready transcript, left pane shows document controls
    // so right pane is 100% clean scrollable text + audio player; user can switch back to Записи anytime.
    var showLeftControlsForDoc by rememberSaveable(selectedDocId) { mutableStateOf(true) }
    val showingDocumentReaderSplit = useDualPane &&
        destination == DetailDestination.DOCUMENT &&
        selectedDoc != null &&
        selectedCues.isNotEmpty()

    val openFilePicker = {
        openDocLauncher.launch(arrayOf("audio/*", "video/*"))
    }

    val cycleLayoutMode = {
        val next = when (layoutMode) {
            FoldableLayoutMode.AUTO -> FoldableLayoutMode.FOLD_DUAL_PANE
            FoldableLayoutMode.FOLD_DUAL_PANE -> FoldableLayoutMode.COMPACT_SINGLE
            FoldableLayoutMode.COMPACT_SINGLE -> FoldableLayoutMode.AUTO
        }
        viewModel.setLayoutMode(next)
    }

    if (!useDualPane && destination != DetailDestination.EMPTY) {
        BackHandler {
            if (destination == DetailDestination.SETTINGS_GEMINI) {
                viewModel.closeGeminiSettings()
            } else {
                viewModel.openHome()
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { outerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(outerPadding)
        ) {
            if (useDualPane) {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (showingDocumentReaderSplit && showLeftControlsForDoc) {
                        DocumentControlsLeftPane(
                            doc = selectedDoc!!,
                            cues = selectedCues,
                            translationMap = translationMap,
                            proofreadMap = proofreadMap,
                            activeJob = activeJob,
                            viewState = documentViewState,
                            onShowRecordingsList = { showLeftControlsForDoc = false },
                            onOpenSettings = { viewModel.openGeminiSettings(selectedDoc!!.id) },
                            onCancelJob = viewModel::cancelActiveJob,
                            onDismissError = { viewModel.clearDocumentError(selectedDoc!!.id) },
                            onRename = { newName -> viewModel.renameDocument(selectedDoc!!.id, newName) },
                            onDeleteLocalMediaOnly = { viewModel.deleteLocalMediaOnly(selectedDoc!!.id) },
                            onDeleteDocument = { viewModel.deleteDocument(selectedDoc!!.id) },
                            onExport = { fmt -> viewModel.exportDocument(selectedDoc!!, selectedCues, translationMap, fmt) },
                            onShare = viewModel::shareText,
                            onRequestGemini = { op -> viewModel.requestGeminiAction(selectedDoc!!, op) },
                            modifier = Modifier
                                .weight(0.38f)
                                .fillMaxHeight()
                        )
                    } else {
                        HomeListPane(
                            documents = documents,
                            selectedDocumentId = selectedDocId,
                            searchQuery = searchQuery,
                            activeJob = activeJob,
                            layoutMode = layoutMode,
                            isDualPaneActive = true,
                            onSearchChange = viewModel::setSearchQuery,
                            onCycleLayoutMode = cycleLayoutMode,
                            onOpenSettings = { viewModel.openGeminiSettings(null) },
                            onSelectDocument = { id ->
                                showLeftControlsForDoc = true
                                viewModel.openDocument(id)
                            },
                            onDeleteDocument = viewModel::deleteDocument,
                            onDeleteDocuments = viewModel::deleteDocuments,
                            onRecordVoice = viewModel::openPrepareVoice,
                            onOpenFile = openFilePicker,
                            onPasteUrl = { viewModel.openPrepareUrl() },
                            modifier = Modifier
                                .weight(0.38f)
                                .fillMaxHeight()
                        )
                    }
                    VerticalDivider()
                    Box(
                        modifier = Modifier
                            .weight(0.62f)
                            .fillMaxHeight()
                    ) {
                        DetailPaneRouter(
                            destination = destination,
                            showBackButton = false,
                            readerOnlyMode = showingDocumentReaderSplit,
                            documentViewState = documentViewState,
                            viewModel = viewModel,
                            selectedDoc = selectedDoc,
                            selectedCues = selectedCues,
                            translationMap = translationMap,
                            proofreadMap = proofreadMap,
                            activeJob = activeJob,
                            recordingState = recordingState,
                            voiceLang = voiceLang,
                            prepareFile = prepareFile,
                            prepareUrl = prepareUrl,
                            geminiSettings = geminiSettings,
                            ytDlpState = ytDlpState,
                            layoutMode = layoutMode,
                            themePref = themePref,
                            hasMicPermission = hasMicPermission,
                            micDeniedMessage = micDeniedMessage,
                            onRequestMicAndStart = {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    hasMicPermission = true
                                    viewModel.startVoiceRecording()
                                } else {
                                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            onOpenFilePicker = openFilePicker
                        )
                    }
                }
            } else {
                if (destination == DetailDestination.EMPTY) {
                    HomeListPane(
                        documents = documents,
                        selectedDocumentId = selectedDocId,
                        searchQuery = searchQuery,
                        activeJob = activeJob,
                        layoutMode = layoutMode,
                        isDualPaneActive = false,
                        onSearchChange = viewModel::setSearchQuery,
                        onCycleLayoutMode = cycleLayoutMode,
                        onOpenSettings = { viewModel.openGeminiSettings(null) },
                        onSelectDocument = viewModel::openDocument,
                        onDeleteDocument = viewModel::deleteDocument,
                        onDeleteDocuments = viewModel::deleteDocuments,
                        onRecordVoice = viewModel::openPrepareVoice,
                        onOpenFile = openFilePicker,
                        onPasteUrl = { viewModel.openPrepareUrl() },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    DetailPaneRouter(
                        destination = destination,
                        showBackButton = true,
                        readerOnlyMode = false,
                        documentViewState = documentViewState,
                        viewModel = viewModel,
                        selectedDoc = selectedDoc,
                        selectedCues = selectedCues,
                        translationMap = translationMap,
                        proofreadMap = proofreadMap,
                        activeJob = activeJob,
                        recordingState = recordingState,
                        voiceLang = voiceLang,
                        prepareFile = prepareFile,
                        prepareUrl = prepareUrl,
                        geminiSettings = geminiSettings,
                        ytDlpState = ytDlpState,
                        layoutMode = layoutMode,
                        themePref = themePref,
                        hasMicPermission = hasMicPermission,
                        micDeniedMessage = micDeniedMessage,
                        onRequestMicAndStart = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                hasMicPermission = true
                                viewModel.startVoiceRecording()
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        onOpenFilePicker = openFilePicker
                    )
                }
            }
        }
    }

    pendingConsent?.let { consent ->
        GeminiConsentDialog(
            pending = consent,
            alreadyConfirmedFreeTierInSession = geminiSettings.freeTierConfirmedInSession,
            alreadyAcceptedDataConsent = geminiSettings.dataConsentAccepted,
            onDismiss = viewModel::dismissGeminiConsent,
            onConfirm = viewModel::confirmAndStartGemini
        )
    }
}

@Composable
private fun DetailPaneRouter(
    destination: DetailDestination,
    showBackButton: Boolean,
    readerOnlyMode: Boolean,
    documentViewState: DocumentViewState,
    viewModel: MainViewModel,
    selectedDoc: com.yt2txt.app.data.db.TranscriptDocumentEntity?,
    selectedCues: List<com.yt2txt.app.asr.TranscriptCue>,
    translationMap: Map<Int, String>,
    proofreadMap: Map<Int, String>,
    activeJob: com.yt2txt.app.worker.ActiveJobUiState,
    recordingState: com.yt2txt.app.service.RecordingState,
    voiceLang: String,
    prepareFile: com.yt2txt.app.ui.PrepareFileDraft,
    prepareUrl: com.yt2txt.app.ui.PrepareUrlDraft,
    geminiSettings: com.yt2txt.app.ui.GeminiSettingsUiState,
    ytDlpState: com.yt2txt.app.ui.YtDlpUiState,
    layoutMode: FoldableLayoutMode,
    themePref: com.yt2txt.app.ui.theme.ThemePreference,
    hasMicPermission: Boolean,
    micDeniedMessage: String?,
    onRequestMicAndStart: () -> Unit,
    onOpenFilePicker: () -> Unit
) {
    when (destination) {
        DetailDestination.EMPTY -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Оберіть запис зі списку або створіть нову розшифровку.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp)
                )
            }
        }
        DetailDestination.PREPARE_VOICE -> {
            PrepareVoiceScreen(
                recordingState = recordingState,
                selectedLanguage = voiceLang,
                hasMicPermission = hasMicPermission,
                micPermissionDeniedMessage = micDeniedMessage,
                showBackButton = showBackButton,
                onBack = viewModel::openHome,
                onLanguageSelected = viewModel::setVoiceLanguage,
                onRequestMicAndStart = onRequestMicAndStart,
                onPause = viewModel::pauseVoiceRecording,
                onResume = viewModel::resumeVoiceRecording,
                onFinish = viewModel::finishVoiceRecording,
                onCancel = viewModel::cancelVoiceRecording,
                onOpenLocalFileFallback = onOpenFilePicker
            )
        }
        DetailDestination.PREPARE_FILE -> {
            PrepareFileScreen(
                draft = prepareFile,
                showBackButton = showBackButton,
                onBack = viewModel::openHome,
                onChooseAnotherFile = onOpenFilePicker,
                onLanguageSelected = viewModel::setFileLanguage,
                onStartTranscribe = viewModel::startFileTranscription
            )
        }
        DetailDestination.PREPARE_URL -> {
            PrepareUrlScreen(
                draft = prepareUrl,
                showBackButton = showBackButton,
                onBack = viewModel::openHome,
                onInputChange = viewModel::updateUrlInput,
                onAppendClipboard = viewModel::appendUrlFromClipboard,
                onClearInput = viewModel::clearUrlInput,
                onLanguageSelected = viewModel::setUrlLanguage,
                onStartTranscribe = viewModel::startUrlTranscription,
                onOpenLocalFileFallback = onOpenFilePicker
            )
        }
        DetailDestination.DOCUMENT -> {
            val doc = selectedDoc
            if (doc == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Завантаження документа…")
                }
            } else {
                DocumentDetailScreen(
                    doc = doc,
                    cues = selectedCues,
                    translationMap = translationMap,
                    proofreadMap = proofreadMap,
                    activeJob = activeJob,
                    hasPlayableMedia = viewModel.isPlayableMediaAvailable(doc),
                    showBackButton = showBackButton,
                    readerOnlyMode = readerOnlyMode,
                    viewState = documentViewState,
                    onBack = viewModel::openHome,
                    onCancelJob = viewModel::cancelActiveJob,
                    onRetry = { manualLang -> viewModel.retryDocument(doc.id, manualLang) },
                    onRetryWithUrl = { newUrl -> viewModel.retryDocumentWithUrl(doc.id, newUrl) },
                    onDismissError = { viewModel.clearDocumentError(doc.id) },
                    onRename = { newName -> viewModel.renameDocument(doc.id, newName) },
                    onDeleteLocalMediaOnly = { viewModel.deleteLocalMediaOnly(doc.id) },
                    onDeleteDocument = { viewModel.deleteDocument(doc.id) },
                    onExport = { fmt -> viewModel.exportDocument(doc, selectedCues, translationMap, fmt) },
                    onShare = viewModel::shareText,
                    onRequestGemini = { op -> viewModel.requestGeminiAction(doc, op) }
                )
            }
        }
        DetailDestination.SETTINGS_GEMINI -> {
            SettingsScreen(
                state = geminiSettings,
                ytDlpState = ytDlpState,
                layoutMode = layoutMode,
                themePreference = themePref,
                onBack = viewModel::closeGeminiSettings,
                onLayoutModeChange = viewModel::setLayoutMode,
                onThemeChange = viewModel::setThemePreference,
                onYtDlpChannelChange = viewModel::setYtDlpChannel,
                onUpdateYtDlp = viewModel::updateYtDlp,
                onKeyInputChange = viewModel::updateGeminiKeyInput,
                onVerifyAndRefresh = viewModel::verifyKeyAndRefreshModels,
                onDeleteKey = viewModel::deleteGeminiKey,
                onModelSearchChange = viewModel::updateGeminiModelSearch,
                onSelectModel = viewModel::selectGeminiModel,
                onDataConsentChange = viewModel::setDataConsentAccepted,
                onFreeTierConfirmedChange = viewModel::setFreeTierConfirmedInSession
            )
        }
    }
}
