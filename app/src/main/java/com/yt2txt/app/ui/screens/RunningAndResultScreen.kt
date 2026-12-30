package com.yt2txt.app.ui.screens

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.yt2txt.app.asr.TranscriptCue
import com.yt2txt.app.asr.TranscriptSegmenter
import com.yt2txt.app.data.db.DocumentStatus
import com.yt2txt.app.data.db.TranscriptDocumentEntity
import com.yt2txt.app.gemini.GeminiOperation
import com.yt2txt.app.network.UrlValidationResult
import com.yt2txt.app.network.UrlValidator
import com.yt2txt.app.ui.PendingGeminiConsent
import com.yt2txt.app.ui.components.LanguageSelectorRow
import com.yt2txt.app.ui.components.StatusBadge
import com.yt2txt.app.ui.components.languageDisplayLabel
import com.yt2txt.app.ui.theme.TabularTimestampStyle
import com.yt2txt.app.worker.ActiveJobUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

enum class ResultTab {
    ORIGINAL,
    TRANSLATION,
    SUMMARY
}

/**
 * Shared UI state connecting Left Controls Pane and Right Reader+Player Pane on unfolded Pixel Fold
 * (and also used within the compact single-pane Result screen).
 */
@Stable
class DocumentViewState {
    var selectedTab by mutableStateOf(ResultTab.ORIGINAL)
    var useProofread by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var currentMatchCursor by mutableIntStateOf(0)
    var scrollToMatchTrigger by mutableIntStateOf(0)

    fun resetForNewDocument() {
        selectedTab = ResultTab.ORIGINAL
        useProofread = false
        searchQuery = ""
        currentMatchCursor = 0
        scrollToMatchTrigger = 0
    }
}

@Composable
fun rememberDocumentViewState(documentId: String?): DocumentViewState {
    val state = remember { DocumentViewState() }
    LaunchedEffect(documentId) {
        state.resetForNewDocument()
    }
    return state
}

/**
 * Compact single-pane OR clean right-side reader+player view for a document.
 *
 * When [readerOnlyMode] is true (unfolded Pixel Fold right pane):
 * - Displays ONLY the scrollable timed transcript + slim docked bottom audio player (zero button clutter!).
 * When [readerOnlyMode] is false (folded / compact single-pane):
 * - Uses a compact TopAppBar with Search, Gemini, and Overflow (Copy/Share/Export/Manage) icons,
 *   optional slim single-row tab switcher (only if translation/summary exists),
 *   full-height scrollable transcript, and slim docked bottom audio player.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentDetailScreen(
    doc: TranscriptDocumentEntity,
    cues: List<TranscriptCue>,
    translationMap: Map<Int, String>,
    proofreadMap: Map<Int, String>,
    activeJob: ActiveJobUiState,
    hasPlayableMedia: Boolean,
    showBackButton: Boolean,
    readerOnlyMode: Boolean,
    viewState: DocumentViewState,
    onBack: () -> Unit,
    onCancelJob: () -> Unit,
    onRetry: (manualLang: String?) -> Unit,
    onRetryWithUrl: (newUrl: String) -> Unit,
    onDismissError: () -> Unit,
    onRename: (String) -> Unit,
    onDeleteLocalMediaOnly: () -> Unit,
    onDeleteDocument: () -> Unit,
    onExport: (format: String) -> Unit,
    onShare: (title: String, text: String) -> Unit,
    onRequestGemini: (GeminiOperation) -> Unit
) {
    val isRunningThisDoc = activeJob.isRunning && activeJob.documentId == doc.id
    val docStatus = runCatching { DocumentStatus.valueOf(doc.status) }.getOrDefault(DocumentStatus.FAILED)

    if (cues.isEmpty()) {
        ExecutionScreen(
            doc = doc,
            docStatus = docStatus,
            activeJob = activeJob,
            isRunningThisDoc = isRunningThisDoc,
            showBackButton = showBackButton,
            onBack = onBack,
            onCancel = onCancelJob,
            onRetry = onRetry,
            onRetryWithUrl = onRetryWithUrl
        )
        return
    }

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var showSearch by rememberSaveable(doc.id) { mutableStateOf(false) }
    var showGeminiMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameDraft by remember(doc.title) { mutableStateOf(doc.title) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val mediaUriString = remember(doc.localMediaPath, doc.sourceUri, hasPlayableMedia) {
        if (!hasPlayableMedia) null
        else if (!doc.localMediaPath.isNullOrBlank() && File(doc.localMediaPath).isFile) {
            Uri.fromFile(File(doc.localMediaPath)).toString()
        } else {
            doc.sourceUri
        }
    }

    val exoPlayer = remember(mediaUriString) {
        if (mediaUriString == null) null
        else ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.parse(mediaUriString)))
            prepare()
        }
    }

    var isPlaying by remember { mutableStateOf(false) }
    var playbackPositionMs by rememberSaveable(doc.id) { mutableLongStateOf(0L) }
    var playbackDurationMs by remember { mutableLongStateOf(doc.durationMs) }
    var playbackSpeed by rememberSaveable(doc.id) { mutableFloatStateOf(1.0f) }

    DisposableEffect(exoPlayer) {
        val player = exoPlayer ?: return@DisposableEffect onDispose { }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player.duration > 0L) {
                    playbackDurationMs = player.duration
                }
            }
        }
        player.addListener(listener)
        if (playbackPositionMs > 0L) {
            player.seekTo(playbackPositionMs)
        }
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(exoPlayer, isPlaying) {
        val player = exoPlayer ?: return@LaunchedEffect
        while (true) {
            playbackPositionMs = player.currentPosition.coerceAtLeast(0L)
            if (player.duration > 0L) playbackDurationMs = player.duration
            delay(if (isPlaying) 120L else 500L)
        }
    }

    val activeCueIndex = remember(cues, playbackPositionMs) {
        cues.indexOfFirst { playbackPositionMs in it.startMs..it.endMs }
            .takeIf { it >= 0 }
            ?: cues.indexOfLast { it.startMs <= playbackPositionMs }
    }

    val listState = rememberLazyListState()
    var autoScrollEnabled by rememberSaveable(doc.id) { mutableStateOf(true) }
    var manualSeekCounter by remember { mutableIntStateOf(0) }

    // Pause auto-scroll ONLY on actual user finger drag, never on programmatic animateScrollToItem
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                autoScrollEnabled = false
            }
        }
    }

    val displayCues = remember(cues, translationMap, proofreadMap, viewState.selectedTab, viewState.useProofread) {
        cues.map { cue ->
            val text = when (viewState.selectedTab) {
                ResultTab.TRANSLATION -> translationMap[cue.segmentId] ?: cue.text
                ResultTab.ORIGINAL -> if (viewState.useProofread) (proofreadMap[cue.segmentId] ?: cue.text) else cue.text
                ResultTab.SUMMARY -> cue.text
            }
            cue.copy(text = text)
        }
    }

    val matchingIndices = remember(displayCues, viewState.searchQuery) {
        if (viewState.searchQuery.isBlank()) emptyList()
        else {
            val q = viewState.searchQuery.trim().lowercase()
            displayCues.mapIndexedNotNull { idx, cue ->
                if (cue.text.lowercase().contains(q)) idx else null
            }
        }
    }

    // Scroll to search match when triggered from either compact bar or left controls pane
    LaunchedEffect(viewState.scrollToMatchTrigger) {
        if (viewState.scrollToMatchTrigger > 0 && matchingIndices.isNotEmpty()) {
            val targetIdx = matchingIndices[viewState.currentMatchCursor % matchingIndices.size]
            autoScrollEnabled = false
            listState.animateScrollToItem(index = targetIdx)
        }
    }

    // Smoothly follow active cue whenever audio plays, transitions timestamps, or user seeks slider
    LaunchedEffect(activeCueIndex, autoScrollEnabled, isPlaying, viewState.selectedTab, manualSeekCounter) {
        val shouldFollow = isPlaying || manualSeekCounter > 0
        if (autoScrollEnabled && shouldFollow && activeCueIndex >= 0 && viewState.selectedTab != ResultTab.SUMMARY) {
            val viewportHeight = listState.layoutInfo.viewportSize.height
            val topOffset = if (activeCueIndex > 0 && viewportHeight > 0) -(viewportHeight / 4) else 0
            listState.animateScrollToItem(index = activeCueIndex, scrollOffset = topOffset)
        }
    }

    val hasTranslation = translationMap.isNotEmpty()
    val hasProofread = proofreadMap.isNotEmpty()
    val hasSummary = !doc.summaryText.isNullOrBlank()
    val showTabStrip = !readerOnlyMode && (hasTranslation || hasSummary || hasProofread)

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            if (!readerOnlyMode) {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = doc.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.semantics { heading() }
                            )
                            Text(
                                text = buildString {
                                    append(languageDisplayLabel(doc.detectedLanguage ?: doc.requestedLanguage))
                                    if (doc.durationMs > 0L) {
                                        append(" • ")
                                        append(TranscriptSegmenter.formatDisplayTime(doc.durationMs))
                                    }
                                },
                                style = TabularTimestampStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    },
                    navigationIcon = {
                        if (showBackButton) {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "До списку записів")
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            showSearch = !showSearch
                            if (!showSearch) viewState.searchQuery = ""
                        }) {
                            Icon(
                                if (showSearch) Icons.Default.Close else Icons.Default.Search,
                                contentDescription = "Пошук по тексту"
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { showGeminiMenu = true },
                                enabled = !isRunningThisDoc
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = "Дії Gemini")
                            }
                            GeminiActionsDropdown(
                                expanded = showGeminiMenu,
                                doc = doc,
                                onDismiss = { showGeminiMenu = false },
                                onRequestGemini = onRequestGemini
                            )
                        }
                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Меню дій")
                            }
                            DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Копіювати текст") },
                                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                                    onClick = {
                                        showMoreMenu = false
                                        val text = when (viewState.selectedTab) {
                                            ResultTab.SUMMARY -> doc.summaryText.orEmpty()
                                            else -> TranscriptSegmenter.exportTxt(displayCues)
                                        }
                                        clipboard.setText(AnnotatedString(text))
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Поділитися") },
                                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                    onClick = {
                                        showMoreMenu = false
                                        val text = when (viewState.selectedTab) {
                                            ResultTab.SUMMARY -> doc.summaryText.orEmpty()
                                            else -> TranscriptSegmenter.exportTxt(displayCues)
                                        }
                                        onShare(doc.title, text)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Експортувати файл…") },
                                    leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                                    onClick = {
                                        showMoreMenu = false
                                        showExportDialog = true
                                    }
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Перейменувати") },
                                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                    onClick = {
                                        showMoreMenu = false
                                        renameDraft = doc.title
                                        showRenameDialog = true
                                    }
                                )
                                if (!doc.localMediaPath.isNullOrBlank()) {
                                    DropdownMenuItem(
                                        text = { Text("Видалити лише локальне аудіо") },
                                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                                        onClick = {
                                            showMoreMenu = false
                                            onDeleteLocalMediaOnly()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Видалити запис повністю") },
                                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                                    onClick = {
                                        showMoreMenu = false
                                        showDeleteConfirm = true
                                    }
                                )
                            }
                        }
                    }
                )
            }
        },
        bottomBar = {
            // Slim docked audio player at the bottom — keeps maximum vertical space for scrolling text!
            if (exoPlayer != null) {
                DockedMiniPlayerBar(
                    isPlaying = isPlaying,
                    positionMs = playbackPositionMs,
                    durationMs = playbackDurationMs.coerceAtLeast(doc.durationMs).coerceAtLeast(1L),
                    speed = playbackSpeed,
                    onTogglePlay = {
                        if (exoPlayer.isPlaying) {
                            exoPlayer.pause()
                        } else {
                            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                                exoPlayer.seekTo(0L)
                                playbackPositionMs = 0L
                            }
                            autoScrollEnabled = true
                            exoPlayer.play()
                        }
                    },
                    onSeek = { targetMs ->
                        exoPlayer.seekTo(targetMs)
                        playbackPositionMs = targetMs
                        autoScrollEnabled = true
                        manualSeekCounter++
                    },
                    onCycleSpeed = {
                        val next = when (playbackSpeed) {
                            1.0f -> 1.25f
                            1.25f -> 1.5f
                            1.5f -> 2.0f
                            else -> 1.0f
                        }
                        playbackSpeed = next
                        exoPlayer.setPlaybackSpeed(next)
                    }
                )
            } else {
                Surface(
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = doc.localMediaNote
                            ?: "Вихідний аудіофайл недоступний, текст збережено.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        },
        floatingActionButton = {
            if (!autoScrollEnabled && activeCueIndex >= 0 && viewState.selectedTab != ResultTab.SUMMARY && exoPlayer != null) {
                SmallFloatingActionButton(
                    onClick = {
                        autoScrollEnabled = true
                        scope.launch {
                            val viewportHeight = listState.layoutInfo.viewportSize.height
                            val topOffset = if (activeCueIndex > 0 && viewportHeight > 0) -(viewportHeight / 4) else 0
                            listState.animateScrollToItem(index = activeCueIndex, scrollOffset = topOffset)
                        }
                    }
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = "Повернутися до активної фрази")
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!readerOnlyMode) {
                if (isRunningThisDoc) {
                    CompactJobProgressBanner(
                        stageLabel = activeJob.stageLabel,
                        progress = activeJob.progress,
                        onCancel = onCancelJob,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }

                if (!isRunningThisDoc && !doc.errorMessage.isNullOrBlank()) {
                    DismissibleErrorBanner(
                        message = doc.errorMessage,
                        partialHint = if (doc.translationStatus == "PARTIAL") {
                            "Частковий переклад: ${translationMap.size} із ${cues.size} сегментів збережено."
                        } else null,
                        onDismiss = onDismissError,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }

                if (showSearch) {
                    InlineSearchBar(
                        query = viewState.searchQuery,
                        matchCount = matchingIndices.size,
                        currentCursor = viewState.currentMatchCursor,
                        onQueryChange = {
                            viewState.searchQuery = it
                            viewState.currentMatchCursor = 0
                        },
                        onPrev = {
                            if (matchingIndices.isNotEmpty()) {
                                viewState.currentMatchCursor =
                                    (viewState.currentMatchCursor - 1 + matchingIndices.size) % matchingIndices.size
                                viewState.scrollToMatchTrigger++
                            }
                        },
                        onNext = {
                            if (matchingIndices.isNotEmpty()) {
                                viewState.currentMatchCursor = (viewState.currentMatchCursor + 1) % matchingIndices.size
                                viewState.scrollToMatchTrigger++
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }

                // Slim single-row segmented switcher ONLY when translation/summary/proofread exists
                if (showTabStrip) {
                    CompactModeSegmentedBar(
                        selectedTab = viewState.selectedTab,
                        hasTranslation = hasTranslation,
                        hasSummary = hasSummary,
                        hasProofread = hasProofread,
                        useProofread = viewState.useProofread,
                        onSelectTab = { viewState.selectedTab = it },
                        onToggleProofread = { viewState.useProofread = !viewState.useProofread },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            // Main scrollable reading area — occupies maximum screen height!
            if (viewState.selectedTab == ResultTab.SUMMARY) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Конспект",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() }
                    )
                    if (!doc.summaryModel.isNullOrBlank()) {
                        Text(
                            text = "Модель: ${doc.summaryModel}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = doc.summaryText.orEmpty(),
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(displayCues, key = { _, cue -> cue.segmentId }) { index, cue ->
                        val isActive = index == activeCueIndex && exoPlayer != null
                        val isSearchHit = index in matchingIndices
                        TranscriptCueRow(
                            cue = cue,
                            isActive = isActive,
                            searchQuery = if (isSearchHit) viewState.searchQuery else "",
                            isUntranslatedFallback = viewState.selectedTab == ResultTab.TRANSLATION && !translationMap.containsKey(cue.segmentId),
                            onClick = {
                                exoPlayer?.let { player ->
                                    player.seekTo(cue.startMs)
                                    playbackPositionMs = cue.startMs
                                    if (!player.isPlaying) player.play()
                                    autoScrollEnabled = true
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showExportDialog) {
        ExportFormatDialog(
            hasTranslation = hasTranslation,
            hasSummary = hasSummary,
            onDismiss = { showExportDialog = false },
            onExport = { fmt ->
                showExportDialog = false
                onExport(fmt)
            }
        )
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Перейменувати запис") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    label = { Text("Назва") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onRename(renameDraft)
                    showRenameDialog = false
                }) { Text("Зберегти") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Скасувати") }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Видалити запис?") },
            text = { Text("Розшифровку, переклад і приватну копію аудіо буде видалено. Оригінальний файл користувача поза застосунком не змінюється.") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    onDeleteDocument()
                }) { Text("Видалити") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Скасувати") }
            }
        )
    }
}

/**
 * Dedicated Left-Side Document Controls Pane for unfolded Pixel Fold 2023:
 * keeps all controls, search, Gemini, export, and metadata on the LEFT screen
 * so the RIGHT screen is 100% clean scrollable timed text + audio player.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DocumentControlsLeftPane(
    doc: TranscriptDocumentEntity,
    cues: List<TranscriptCue>,
    translationMap: Map<Int, String>,
    proofreadMap: Map<Int, String>,
    activeJob: ActiveJobUiState,
    viewState: DocumentViewState,
    onShowRecordingsList: () -> Unit,
    onOpenSettings: () -> Unit,
    onCancelJob: () -> Unit,
    onDismissError: () -> Unit,
    onRename: (String) -> Unit,
    onDeleteLocalMediaOnly: () -> Unit,
    onDeleteDocument: () -> Unit,
    onExport: (format: String) -> Unit,
    onShare: (title: String, text: String) -> Unit,
    onRequestGemini: (GeminiOperation) -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    val isRunningThisDoc = activeJob.isRunning && activeJob.documentId == doc.id
    val hasTranslation = translationMap.isNotEmpty()
    val hasProofread = proofreadMap.isNotEmpty()
    val hasSummary = !doc.summaryText.isNullOrBlank()
    val isUk = doc.detectedLanguage.equals("uk", ignoreCase = true)

    var showRenameDialog by remember { mutableStateOf(false) }
    var renameDraft by remember(doc.title) { mutableStateOf(doc.title) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }

    val displayCues = remember(cues, translationMap, proofreadMap, viewState.selectedTab, viewState.useProofread) {
        cues.map { cue ->
            val text = when (viewState.selectedTab) {
                ResultTab.TRANSLATION -> translationMap[cue.segmentId] ?: cue.text
                ResultTab.ORIGINAL -> if (viewState.useProofread) (proofreadMap[cue.segmentId] ?: cue.text) else cue.text
                ResultTab.SUMMARY -> cue.text
            }
            cue.copy(text = text)
        }
    }

    val matchingCount = remember(displayCues, viewState.searchQuery) {
        if (viewState.searchQuery.isBlank()) 0
        else {
            val q = viewState.searchQuery.trim().lowercase()
            displayCues.count { it.text.lowercase().contains(q) }
        }
    }

    Scaffold(
        modifier = modifier.imePadding(),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onShowRecordingsList) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "До списку записів")
                    }
                },
                title = {
                    Text(
                        text = "Керування",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() }
                    )
                },
                actions = {
                    IconButton(onClick = {
                        renameDraft = doc.title
                        showRenameDialog = true
                    }) {
                        Icon(Icons.Default.Edit, contentDescription = "Перейменувати")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Document metadata summary
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = doc.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(languageDisplayLabel(doc.detectedLanguage ?: doc.requestedLanguage))
                        if (doc.durationMs > 0L) {
                            append(" • ")
                            append(TranscriptSegmenter.formatDisplayTime(doc.durationMs))
                        }
                        append(" • ")
                        append("${cues.size} фраз")
                    },
                    style = TabularTimestampStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (isRunningThisDoc) {
                CompactJobProgressBanner(
                    stageLabel = activeJob.stageLabel,
                    progress = activeJob.progress,
                    onCancel = onCancelJob
                )
            }

            if (!isRunningThisDoc && !doc.errorMessage.isNullOrBlank()) {
                DismissibleErrorBanner(
                    message = doc.errorMessage,
                    partialHint = if (doc.translationStatus == "PARTIAL") {
                        "Частковий переклад: ${translationMap.size} із ${cues.size}."
                    } else null,
                    onDismiss = onDismissError
                )
            }

            // View mode switcher (unified compact segmented control)
            Text("Режим тексту", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            CompactModeSegmentedBar(
                selectedTab = viewState.selectedTab,
                hasTranslation = hasTranslation,
                hasSummary = hasSummary,
                hasProofread = hasProofread,
                useProofread = viewState.useProofread,
                onSelectTab = { viewState.selectedTab = it },
                onToggleProofread = { viewState.useProofread = !viewState.useProofread }
            )

            // Search inside transcript
            InlineSearchBar(
                query = viewState.searchQuery,
                matchCount = matchingCount,
                currentCursor = viewState.currentMatchCursor,
                onQueryChange = {
                    viewState.searchQuery = it
                    viewState.currentMatchCursor = 0
                },
                onPrev = {
                    if (matchingCount > 0) {
                        viewState.currentMatchCursor = (viewState.currentMatchCursor - 1 + matchingCount) % matchingCount
                        viewState.scrollToMatchTrigger++
                    }
                },
                onNext = {
                    if (matchingCount > 0) {
                        viewState.currentMatchCursor = (viewState.currentMatchCursor + 1) % matchingCount
                        viewState.scrollToMatchTrigger++
                    }
                }
            )

            HorizontalDivider()

            // Gemini actions
            Text("Gemini", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { onRequestGemini(GeminiOperation.TRANSLATE_UK) },
                    enabled = !isRunningThisDoc && !isUk,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (isUk) "Уже українською"
                        else if (doc.translationStatus == "PARTIAL") "Продовжити переклад UK"
                        else "Перекласти українською",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { onRequestGemini(GeminiOperation.PROOFREAD) },
                        enabled = !isRunningThisDoc,
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text("Пунктуація", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = { onRequestGemini(GeminiOperation.SUMMARY) },
                        enabled = !isRunningThisDoc,
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text("Конспект", maxLines = 1, softWrap = false)
                    }
                }
            }

            HorizontalDivider()

            // Export & share actions
            Text("Експорт і текст", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val text = when (viewState.selectedTab) {
                            ResultTab.SUMMARY -> doc.summaryText.orEmpty()
                            else -> TranscriptSegmenter.exportTxt(displayCues)
                        }
                        clipboard.setText(AnnotatedString(text))
                    },
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Копіювати", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = {
                        val text = when (viewState.selectedTab) {
                            ResultTab.SUMMARY -> doc.summaryText.orEmpty()
                            else -> TranscriptSegmenter.exportTxt(displayCues)
                        }
                        onShare(doc.title, text)
                    },
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Поділитися", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { showExportDialog = true },
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Експорт…", maxLines = 1, softWrap = false)
                }
            }

            HorizontalDivider()

            // Storage & settings
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!doc.localMediaPath.isNullOrBlank()) {
                    TextButton(onClick = onDeleteLocalMediaOnly) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Видалити лише локальне аудіо")
                    }
                }
                TextButton(onClick = { showDeleteConfirm = true }) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Видалити запис", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onOpenSettings) {
                    Text("Налаштування Gemini / yt-dlp")
                }
            }
        }
    }

    if (showExportDialog) {
        ExportFormatDialog(
            hasTranslation = hasTranslation,
            hasSummary = hasSummary,
            onDismiss = { showExportDialog = false },
            onExport = { fmt ->
                showExportDialog = false
                onExport(fmt)
            }
        )
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Перейменувати запис") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    label = { Text("Назва") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onRename(renameDraft)
                    showRenameDialog = false
                }) { Text("Зберегти") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Скасувати") }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Видалити запис?") },
            text = { Text("Розшифровку, переклад і приватну копію аудіо буде видалено. Оригінальний файл користувача поза застосунком не змінюється.") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    onDeleteDocument()
                }) { Text("Видалити") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Скасувати") }
            }
        )
    }
}

@Composable
private fun GeminiActionsDropdown(
    expanded: Boolean,
    doc: TranscriptDocumentEntity,
    onDismiss: () -> Unit,
    onRequestGemini: (GeminiOperation) -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        val isUk = doc.detectedLanguage.equals("uk", ignoreCase = true)
        DropdownMenuItem(
            text = {
                Text(
                    if (isUk) "Перекласти українською (уже українська)"
                    else if (doc.translationStatus == "PARTIAL") "Продовжити переклад українською"
                    else "Перекласти українською"
                )
            },
            enabled = !isUk,
            onClick = {
                onDismiss()
                onRequestGemini(GeminiOperation.TRANSLATE_UK)
            }
        )
        DropdownMenuItem(
            text = { Text("Пунктуація та виправлення") },
            onClick = {
                onDismiss()
                onRequestGemini(GeminiOperation.PROOFREAD)
            }
        )
        DropdownMenuItem(
            text = { Text("Зробити конспект") },
            onClick = {
                onDismiss()
                onRequestGemini(GeminiOperation.SUMMARY)
            }
        )
    }
}

@Composable
private fun ExportFormatDialog(
    hasTranslation: Boolean,
    hasSummary: Boolean,
    onDismiss: () -> Unit,
    onExport: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Експорт у файл (UTF-8)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onExport("txt") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Оригінал TXT (.txt)")
                }
                TextButton(onClick = { onExport("srt") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Оригінал субтитри (.srt)")
                }
                TextButton(onClick = { onExport("json") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Оригінал JSON (сумісний із yt2txt)")
                }
                if (hasTranslation) {
                    HorizontalDivider()
                    TextButton(onClick = { onExport("uk.txt") }, modifier = Modifier.fillMaxWidth()) {
                        Text("Переклад українською (.uk.txt)")
                    }
                    TextButton(onClick = { onExport("uk.srt") }, modifier = Modifier.fillMaxWidth()) {
                        Text("Переклад субтитри (.uk.srt)")
                    }
                }
                if (hasSummary) {
                    HorizontalDivider()
                    TextButton(onClick = { onExport("summary.txt") }, modifier = Modifier.fillMaxWidth()) {
                        Text("Конспект (.summary.txt)")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрити") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactModeSegmentedBar(
    selectedTab: ResultTab,
    hasTranslation: Boolean,
    hasSummary: Boolean,
    hasProofread: Boolean,
    useProofread: Boolean,
    onSelectTab: (ResultTab) -> Unit,
    onToggleProofread: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tabs = buildList {
        add(ResultTab.ORIGINAL to if (hasProofread && useProofread) "Випр." else "Оригінал")
        if (hasTranslation) add(ResultTab.TRANSLATION to "Переклад")
        if (hasSummary) add(ResultTab.SUMMARY to "Конспект")
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
            tabs.forEachIndexed { idx, (tab, label) ->
                SegmentedButton(
                    selected = selectedTab == tab,
                    onClick = { onSelectTab(tab) },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = tabs.size),
                    label = { Text(label, maxLines = 1, softWrap = false) }
                )
            }
        }
        if (hasProofread && selectedTab == ResultTab.ORIGINAL) {
            FilterChip(
                selected = useProofread,
                onClick = onToggleProofread,
                label = { Text("Пункт.", maxLines = 1, softWrap = false) }
            )
        }
    }
}

@Composable
private fun CompactJobProgressBanner(
    stageLabel: String,
    progress: Float?,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stageLabel.ifBlank { "Обробка Gemini…" },
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text("Скасувати")
                }
            }
            if (progress != null) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun DismissibleErrorBanner(
    message: String,
    partialHint: String?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Закрити повідомлення про помилку", modifier = Modifier.size(18.dp))
                }
            }
            if (!partialHint.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(text = partialHint, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun InlineSearchBar(
    query: String,
    matchCount: Int,
    currentCursor: Int,
    onQueryChange: (String) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text("Знайти у тексті…") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        if (matchCount > 0) {
            Text(
                text = "${(currentCursor % matchCount) + 1}/$matchCount",
                style = TabularTimestampStyle
            )
            IconButton(onClick = onPrev, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Попередній збіг")
            }
            IconButton(onClick = onNext, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Наступний збіг")
            }
        }
    }
}

/**
 * Slim single-row docked audio player bar at the bottom of the screen (~60dp height).
 */
@Composable
private fun DockedMiniPlayerBar(
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    speed: Float,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onCycleSpeed: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 4.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onTogglePlay, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Пауза" else "Відтворити"
                    )
                }
                Text(
                    text = TranscriptSegmenter.formatDisplayTime(positionMs),
                    style = TabularTimestampStyle
                )
                Slider(
                    value = positionMs.toFloat().coerceIn(0f, durationMs.toFloat()),
                    onValueChange = { onSeek(it.toLong()) },
                    valueRange = 0f..durationMs.toFloat(),
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 6.dp)
                )
                Text(
                    text = TranscriptSegmenter.formatDisplayTime(durationMs),
                    style = TabularTimestampStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(
                    onClick = onCycleSpeed,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = if (speed == 1.0f) "1x" else "${speed}x",
                        style = TabularTimestampStyle
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExecutionScreen(
    doc: TranscriptDocumentEntity,
    docStatus: DocumentStatus,
    activeJob: ActiveJobUiState,
    isRunningThisDoc: Boolean,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onCancel: () -> Unit,
    onRetry: (manualLang: String?) -> Unit,
    onRetryWithUrl: (newUrl: String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var manualLang by rememberSaveable(doc.id) { mutableStateOf("uk") }
    var editedUrl by rememberSaveable(doc.id, doc.sourceUrl) { mutableStateOf(doc.sourceUrl.orEmpty()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(doc.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Повернутися до історії")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StatusBadge(doc.status)

            if (isRunningThisDoc) {
                Text(
                    text = activeJob.stageLabel.ifBlank { doc.stageMessage ?: "Виконання…" },
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() }
                )
                if (activeJob.progress != null) {
                    LinearProgressIndicator(
                        progress = { activeJob.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Text("Скасувати", maxLines = 1, softWrap = false)
                    }
                    FilledTonalButton(
                        onClick = onBack,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Text("До історії", maxLines = 1, softWrap = false)
                    }
                }
            } else if (docStatus == DocumentStatus.NEEDS_MANUAL_LANGUAGE) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Виявлено непідтримувану мову: ${doc.detectedLanguage ?: "?"}",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = doc.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Text("Оберіть мову вручну (без повторного завантаження):", style = MaterialTheme.typography.titleMedium)
                LanguageSelectorRow(
                    selectedLanguage = manualLang,
                    onSelect = { manualLang = it },
                    includeAuto = false
                )
                Button(
                    onClick = { onRetry(manualLang) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                ) {
                    Text("Розпізнати як ${languageDisplayLabel(manualLang)}")
                }
            } else {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Етап не завершено", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = doc.errorMessage ?: "Обробку зупинено.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                if (!doc.sourceUrl.isNullOrBlank()) {
                    val candidateUrl = remember(editedUrl) {
                        UrlValidator.extractFirstUrl(editedUrl) ?: editedUrl.trim()
                    }
                    val urlCheck = remember(candidateUrl) {
                        UrlValidator.validateUrlSyntax(candidateUrl)
                    }
                    val isUrlValid = urlCheck is UrlValidationResult.Valid
                    val isUrlChanged = candidateUrl != doc.sourceUrl.trim()

                    OutlinedTextField(
                        value = editedUrl,
                        onValueChange = { editedUrl = it },
                        label = { Text("Посилання на медіа") },
                        isError = editedUrl.isNotBlank() && !isUrlValid,
                        supportingText = if (editedUrl.isNotBlank() && urlCheck is UrlValidationResult.Invalid) {
                            { Text(urlCheck.reason) }
                        } else {
                            { Text("Виправте адресу або вставте інше посилання і натисніть «Повторити».") }
                        },
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        val clip = clipboard.getText()?.text.orEmpty().trim()
                                        if (clip.isNotBlank()) {
                                            editedUrl = UrlValidator.extractFirstUrl(clip) ?: clip
                                        }
                                    }
                                ) {
                                    Icon(Icons.Default.ContentPaste, contentDescription = "Вставити з буфера")
                                }
                                if (editedUrl.isNotEmpty()) {
                                    IconButton(onClick = { editedUrl = "" }) {
                                        Icon(Icons.Default.Close, contentDescription = "Очистити посилання")
                                    }
                                }
                            }
                        },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Button(
                        onClick = {
                            if (isUrlChanged) onRetryWithUrl(editedUrl) else onRetry(null)
                        },
                        enabled = isUrlValid,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (isUrlChanged) "Спробувати з новим посиланням" else "Повторити спробу",
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                } else {
                    Button(
                        onClick = { onRetry(null) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Повторити спробу", maxLines = 1, softWrap = false)
                    }
                }

                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text("Повернутися до історії", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun TranscriptCueRow(
    cue: TranscriptCue,
    isActive: Boolean,
    searchQuery: String,
    isUntranslatedFallback: Boolean,
    onClick: () -> Unit
) {
    val container = if (isActive) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val border = if (isActive) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    Surface(
        color = container,
        shape = RoundedCornerShape(12.dp),
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = TranscriptSegmenter.formatDisplayTime(cue.startMs),
                style = TabularTimestampStyle,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = highlightQuery(cue.text, searchQuery, MaterialTheme.colorScheme.secondaryContainer),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (isUntranslatedFallback) {
                    Text(
                        text = "Ще не перекладено",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun highlightQuery(
    text: String,
    query: String,
    highlightBg: androidx.compose.ui.graphics.Color
): AnnotatedString {
    val q = query.trim()
    if (q.isEmpty()) return AnnotatedString(text)
    val lower = text.lowercase()
    val lowerQ = q.lowercase()
    return buildAnnotatedString {
        var start = 0
        while (start < text.length) {
            val found = lower.indexOf(lowerQ, start)
            if (found < 0) {
                append(text.substring(start))
                break
            }
            append(text.substring(start, found))
            withStyle(SpanStyle(background = highlightBg, fontWeight = FontWeight.Bold)) {
                append(text.substring(found, found + q.length))
            }
            start = found + q.length
        }
    }
}

@Composable
fun GeminiConsentDialog(
    pending: PendingGeminiConsent,
    alreadyConfirmedFreeTierInSession: Boolean,
    alreadyAcceptedDataConsent: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (freeTierConfirmed: Boolean, dataConsentAccepted: Boolean) -> Unit
) {
    var freeTierChecked by remember(pending) { mutableStateOf(alreadyConfirmedFreeTierInSession) }
    var dataConsentChecked by remember(pending) { mutableStateOf(alreadyAcceptedDataConsent) }

    val actionTitle = when (pending.operation) {
        GeminiOperation.TRANSLATE_UK -> "Переклад українською"
        GeminiOperation.PROOFREAD -> "Пунктуація та виправлення тексту"
        GeminiOperation.SUMMARY -> "Створення конспекту"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Підтвердження відправки до Gemini") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Дія: $actionTitle\nМодель: ${pending.model.displayName} (${pending.model.name})",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "До Google буде передано ЛИШЕ текст сегментів та їхні ID. Аудіо, відео, назва файлу, URL джерела та решта історії залишаються на пристрої.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "Увага (Free Tier): у безкоштовному режимі Google може використовувати надісланий текст для покращення продуктів, і його можуть переглядати люди. Не надсилайте конфіденційні або приватні записи.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
                Text(
                    text = "Як перевірити тариф ключа: відкрийте Google AI Studio → Projects (https://aistudio.google.com/projects) та переконайтеся, що Billing Tier саме проєкту цього ключа — Free. Обидві позначки також можна змінити в Налаштуваннях → Gemini.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { freeTierChecked = !freeTierChecked }
                ) {
                    Checkbox(checked = freeTierChecked, onCheckedChange = { freeTierChecked = it })
                    Text(
                        text = "Я перевірив(ла) у Google AI Studio → Projects, що проєкт цього ключа працює на Free Tier.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { dataConsentChecked = !dataConsentChecked }
                ) {
                    Checkbox(checked = dataConsentChecked, onCheckedChange = { dataConsentChecked = it })
                    Text(
                        text = "Я погоджуюся передавати тексти документів до Google Gemini API (зберігається в Налаштуваннях для всіх текстів).",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(freeTierChecked, dataConsentChecked) },
                enabled = freeTierChecked && dataConsentChecked
            ) {
                Text("Надіслати")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Скасувати") }
        }
    )
}
