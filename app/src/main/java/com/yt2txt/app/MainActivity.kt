package com.yt2txt.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import android.content.ClipData
import android.content.Context
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import com.yt2txt.app.service.RecordingPhase
import com.yt2txt.app.service.AudioRecordingService
import com.yt2txt.app.data.DocumentSnapshot
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.yt2txt.app.ui.DetailDestination
import com.yt2txt.app.ui.ExportFile
import com.yt2txt.app.ui.MainViewModel
import com.yt2txt.app.ui.UiEvent
import com.yt2txt.app.ui.screens.AboutScreen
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
import com.yt2txt.app.ui.theme.Yt2TxtTheme
import kotlinx.coroutines.flow.map

internal fun leftPaneWidth(
    available: Dp, fontScale: Float, hingeLeft: Dp? = null, gap: Dp = 1.dp
): Dp? {
    val minimum = 320.dp * fontScale.coerceIn(1f, 1.4f)
    val left = hingeLeft ?: (available * 0.38f).coerceAtLeast(minimum)
    return left.takeIf { it >= minimum && available - it - gap >= minimum }
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIncomingIntent(intent)

        val windowInfoFlow = WindowInfoTracker.getOrCreate(this)
            .windowLayoutInfo(this)
            .map { info ->
                info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
            }

        setContent {
            val foldingFeature by windowInfoFlow.collectAsStateWithLifecycle(initialValue = null)
            val themePref by viewModel.themePreference.collectAsStateWithLifecycle()

            Yt2TxtTheme(themePreference = themePref) {
                Yt2TxtAppRoot(
                    viewModel = viewModel,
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
        if (intent?.action == AudioRecordingService.ACTION_OPEN) {
            viewModel.openPrepareVoice()
            return
        }
        if (intent == null || intent.action != Intent.ACTION_SEND) return
        val extraText = intent.getStringExtra(Intent.EXTRA_TEXT)
        val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        viewModel.handleIncomingShare(uri = streamUri, sharedText = extraText)
    }
}

private class CreateExport : ActivityResultContract<ExportFile, Uri?>() {
    override fun createIntent(context: Context, input: ExportFile): Intent =
        ActivityResultContracts.CreateDocument(input.mimeType).createIntent(context, input.suggestedFileName)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        intent?.data?.takeIf { resultCode == android.app.Activity.RESULT_OK }
}

@Composable
private fun ConfirmAction(title: String, message: String, action: String, onResult: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onResult(false) },
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = { onResult(true) }) { Text(action) } },
        dismissButton = { TextButton(onClick = { onResult(false) }) { Text("Скасувати") } }
    )
}

@Composable
private fun Yt2TxtAppRoot(
    viewModel: MainViewModel,
    foldingFeature: FoldingFeature?
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val documents by viewModel.documents.collectAsStateWithLifecycle()
    val destination by viewModel.destination.collectAsStateWithLifecycle()
    val selectedDocId by viewModel.selectedDocumentId.collectAsStateWithLifecycle()
    val current by viewModel.snapshot.collectAsStateWithLifecycle()
    val snapshot = current?.takeIf { it.document.id == selectedDocId }
    val selectedDoc = snapshot?.document
    val partial by viewModel.partial.collectAsStateWithLifecycle()
    var removeMedia by remember { mutableStateOf<com.yt2txt.app.data.db.TranscriptDocumentEntity?>(null) }
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val activeJob by viewModel.activeJob.collectAsStateWithLifecycle()
    val recordingState by viewModel.recordingState.collectAsStateWithLifecycle()
    val voiceLang by viewModel.voiceLanguage.collectAsStateWithLifecycle()
    val prepareFile by viewModel.prepareFile.collectAsStateWithLifecycle()
    val prepareUrl by viewModel.prepareUrl.collectAsStateWithLifecycle()
    val geminiSettings by viewModel.geminiSettings.collectAsStateWithLifecycle()
    val ytDlpState by viewModel.ytDlpState.collectAsStateWithLifecycle()
    val appUpdateState by viewModel.appUpdateState.collectAsStateWithLifecycle()
    val pendingConsent by viewModel.pendingGeminiConsent.collectAsStateWithLifecycle()
    val themePref by viewModel.themePreference.collectAsStateWithLifecycle()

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

    val createDocLauncher = rememberLauncherForActivityResult(remember { CreateExport() }, viewModel::finishExport)

    var canInstallPackages by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()
        )
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canInstallPackages = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                    context.packageManager.canRequestPackageInstalls()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val startApkInstaller: (Uri) -> Unit = { apkUri ->
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(installIntent)
        } catch (_: android.content.ActivityNotFoundException) {
            // Handled cleanly without crashing
        }
    }

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { _ ->
        canInstallPackages = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
    }

    val openInstallPermissionSettings: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                unknownSourcesLauncher.launch(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            } catch (_: android.content.ActivityNotFoundException) {
                // Device has no unknown-sources settings screen
            }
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
                is UiEvent.ShowSnackbar -> launch { snackbarHostState.showSnackbar(ev.message) }
                is UiEvent.RequestExportFile -> {
                    try {
                        createDocLauncher.launch(ev.file)
                    } catch (_: android.content.ActivityNotFoundException) {
                        viewModel.finishExport(null)
                        launch { snackbarHostState.showSnackbar("Немає програми для збереження файлу.") }
                    }
                }
                is UiEvent.SharePlainText -> {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, ev.subject)
                        if (ev.stream == null) putExtra(Intent.EXTRA_TEXT, ev.text)
                        else {
                            putExtra(Intent.EXTRA_STREAM, ev.stream)
                            clipData = ClipData.newUri(context.contentResolver, ev.subject, ev.stream)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Поділитися розшифровкою"))
                }
                is UiEvent.InstallApk -> {
                    val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                        context.packageManager.canRequestPackageInstalls()
                    canInstallPackages = allowed
                    if (!allowed) {
                        launch {
                            snackbarHostState.showSnackbar("Дозвіл на встановлення з невідомих джерел не надано. Надайте його в Налаштуваннях.")
                        }
                    } else {
                        startApkInstaller(ev.apkUri)
                    }
                }
            }
        }
    }

    val documentViewState = rememberDocumentViewState(selectedDocId, selectedDoc?.textVersion)
    val recordingActive = recordingState.phase == RecordingPhase.RECORDING || recordingState.phase == RecordingPhase.PAUSED
    val openFilePicker = { openDocLauncher.launch(arrayOf("audio/*", "video/*")) }

    if (destination != DetailDestination.EMPTY) {
        BackHandler {
            when (destination) {
                DetailDestination.SETTINGS_GEMINI -> viewModel.closeGeminiSettings()
                DetailDestination.ABOUT -> viewModel.closeAbout()
                else -> viewModel.openHome()
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(padding).windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            val density = LocalDensity.current
            val hinge = foldingFeature?.takeIf { it.orientation == FoldingFeature.Orientation.VERTICAL }
            val inset = WindowInsets.safeDrawing.getLeft(density, LocalLayoutDirection.current)
            val hingeLeft = hinge?.let { with(density) { (it.bounds.left - inset).toDp() } }
            val gap = hinge?.let { with(density) { it.bounds.width().toDp().coerceAtLeast(1.dp) } } ?: 1.dp
            val left = leftPaneWidth(maxWidth, density.fontScale, hingeLeft, gap)
            val dual = left != null
            val controls = dual && destination == DetailDestination.DOCUMENT &&
                snapshot != null && snapshot.cues.isNotEmpty()

            // Keep one stable composition slot for the player and the reader across folds.
            Row(Modifier.fillMaxSize()) {
                if (controls) {
                    val doc = snapshot.document
                    DocumentControlsLeftPane(
                        doc = doc, cues = snapshot.cues, translationMap = snapshot.translation,
                        proofreadMap = snapshot.proofread, activeJob = activeJob,
                        viewState = documentViewState, onShowRecordingsList = viewModel::openHome,
                        onOpenSettings = { viewModel.openGeminiSettings(doc.id) },
                        onCancelJob = viewModel::cancelActiveJob,
                        onDismissError = { viewModel.clearDocumentError(doc.id) },
                        onRename = { viewModel.renameDocument(doc.id, it) },
                        onDeleteLocalMediaOnly = { removeMedia = doc },
                        onDeleteDocument = { viewModel.deleteDocument(doc.id) },
                        onOutput = { format, action -> viewModel.requestOutput(snapshot, format, action) },
                        onRequestGemini = { viewModel.requestGeminiAction(doc, it) },
                        modifier = Modifier.width(checkNotNull(left)).fillMaxHeight()
                    )
                } else if (dual || destination == DetailDestination.EMPTY) {
                    HomeListPane(
                        documents = documents, selectedDocumentId = selectedDocId,
                        searchQuery = searchQuery, activeJob = activeJob, recordingActive = recordingActive,
                        isDualPaneActive = dual, onSearchChange = viewModel::setSearchQuery,
                        onOpenSettings = { viewModel.openGeminiSettings(null) },
                        onOpenAbout = viewModel::openAbout, onSelectDocument = viewModel::openDocument,
                        onDeleteDocument = viewModel::deleteDocument, onDeleteDocuments = viewModel::deleteDocuments,
                        onRecordVoice = viewModel::openPrepareVoice, onOpenFile = openFilePicker,
                        onPasteUrl = { viewModel.openPrepareUrl() },
                        modifier = if (dual) Modifier.width(checkNotNull(left)).fillMaxHeight() else Modifier.fillMaxSize()
                    )
                }
                if (dual) {
                    if (gap > 1.dp) Spacer(Modifier.width(gap)) else VerticalDivider()
                }
                if (dual || destination != DetailDestination.EMPTY) {
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        DetailPaneRouter(
                            destination = destination, showBackButton = true, readerOnlyMode = controls,
                            documentViewState = documentViewState, viewModel = viewModel, snapshot = snapshot,
                            onRemoveMedia = { removeMedia = selectedDoc },
                            activeJob = activeJob, recordingState = recordingState, voiceLang = voiceLang,
                            prepareFile = prepareFile, prepareUrl = prepareUrl, geminiSettings = geminiSettings,
                            ytDlpState = ytDlpState, appUpdateState = appUpdateState, themePref = themePref,
                            canInstallPackages = canInstallPackages, onRequestInstallPermission = openInstallPermissionSettings,
                            hasMicPermission = hasMicPermission,
                            micDeniedMessage = micDeniedMessage,
                            onRequestMicAndStart = {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                    PackageManager.PERMISSION_GRANTED
                                ) {
                                    hasMicPermission = true
                                    viewModel.startVoiceRecording()
                                } else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            onOpenFilePicker = openFilePicker
                        )
                    }
                }
            }
        }
    }

    removeMedia?.let { doc ->
        val warning = if (doc.sourceType == "MICROPHONE") {
            "Це може бути єдина копія голосового запису. Відновити звук буде неможливо. Текст залишиться."
        } else "Аудіо зникне з цього запису. Розшифровка залишиться доступною."
        ConfirmAction("Видалити аудіо «${doc.title}»?", warning, "Видалити") { confirmed ->
            removeMedia = null
            if (confirmed) viewModel.deleteLocalMediaOnly(doc.id)
        }
    }
    partial?.let { request ->
        val name = if (request.format.startsWith("uk.")) "Переклад" else "Виправлення"
        ConfirmAction(
            "$name ще не завершено",
            "Готово фраз: ${request.replacements?.size} із ${request.data.cues.size}. Решту буде вставлено мовою оригіналу без змін.",
            "Продовжити", viewModel::resolvePartial
        )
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
    snapshot: DocumentSnapshot?,
    onRemoveMedia: () -> Unit,
    activeJob: com.yt2txt.app.worker.ActiveJobUiState,
    recordingState: com.yt2txt.app.service.RecordingState,
    voiceLang: String,
    prepareFile: com.yt2txt.app.ui.PrepareFileDraft,
    prepareUrl: com.yt2txt.app.ui.PrepareUrlDraft,
    geminiSettings: com.yt2txt.app.ui.GeminiSettingsUiState,
    ytDlpState: com.yt2txt.app.ui.YtDlpUiState,
    appUpdateState: com.yt2txt.app.ui.AppUpdateUiState,
    themePref: com.yt2txt.app.ui.theme.ThemePreference,
    canInstallPackages: Boolean,
    onRequestInstallPermission: () -> Unit,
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
                onSaveToDownloadsChange = viewModel::setUrlSaveToDownloads,
                onStartTranscribe = viewModel::startUrlTranscription,
                onOpenLocalFileFallback = onOpenFilePicker
            )
        }
        DetailDestination.DOCUMENT -> {
            if (snapshot == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Завантаження документа…")
                }
            } else {
                val doc = snapshot.document
                DocumentDetailScreen(
                    doc = doc,
                    cues = snapshot.cues,
                    translationMap = snapshot.translation,
                    proofreadMap = snapshot.proofread,
                    activeJob = activeJob,
                    hasPlayableMedia = snapshot.playable,
                    showBackButton = showBackButton,
                    readerOnlyMode = readerOnlyMode,
                    viewState = documentViewState,
                    onBack = viewModel::openHome,
                    onCancelJob = viewModel::cancelActiveJob,
                    onRetry = { manualLang -> viewModel.retryDocument(doc.id, manualLang) },
                    onRetryWithUrl = { newUrl -> viewModel.retryDocumentWithUrl(doc.id, newUrl) },
                    onDismissError = { viewModel.clearDocumentError(doc.id) },
                    onRename = { newName -> viewModel.renameDocument(doc.id, newName) },
                    onDeleteLocalMediaOnly = onRemoveMedia,
                    onDeleteDocument = { viewModel.deleteDocument(doc.id) },
                    onOutput = { format, action -> viewModel.requestOutput(snapshot, format, action) },
                    onRequestGemini = { op -> viewModel.requestGeminiAction(doc, op) }
                )
            }
        }
        DetailDestination.SETTINGS_GEMINI -> {
            SettingsScreen(
                state = geminiSettings,
                ytDlpState = ytDlpState,
                themePreference = themePref,
                canInstallPackages = canInstallPackages,
                onRequestInstallPermission = onRequestInstallPermission,
                onBack = viewModel::closeGeminiSettings,
                onThemeChange = viewModel::setThemePreference,
                onYtDlpChannelChange = viewModel::setYtDlpChannel,
                onUpdateYtDlp = viewModel::updateYtDlp,
                onKeyInputChange = viewModel::updateGeminiKeyInput,
                onVerifyAndRefresh = viewModel::verifyKeyAndRefreshModels,
                onDeleteKey = viewModel::deleteGeminiKey,
                onCancelKeyEdit = viewModel::cancelKeyEdit,
                onModelSearchChange = viewModel::updateGeminiModelSearch,
                onSelectModel = viewModel::selectGeminiModel,
                onDataConsentChange = viewModel::setDataConsentAccepted,
                onFreeTierConfirmedChange = viewModel::setFreeTierConfirmedInSession
            )
        }
        DetailDestination.ABOUT -> {
            AboutScreen(
                updateState = appUpdateState,
                onBack = viewModel::closeAbout,
                onCheckUpdate = viewModel::checkForAppUpdate,
                onDownloadAndInstall = viewModel::downloadAndInstallAppUpdate,
                onCancelDownload = viewModel::cancelAppUpdateDownload,
                onInstallDownloaded = viewModel::installDownloadedAppUpdate
            )
        }
    }
}
