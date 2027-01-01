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
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.saveable.listSaver
import com.yt2txt.app.ui.OutputAction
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

    var positionMs by mutableLongStateOf(0L)
    var speed by mutableFloatStateOf(1f)
    var resumePlayback by mutableStateOf(false)
    var showSearch by mutableStateOf(false)

    fun select(tab: ResultTab, proofread: Boolean = useProofread) {
        selectedTab = tab
        useProofread = proofread
        currentMatchCursor = 0
    }

    fun textFormat() = when (selectedTab) {
        ResultTab.SUMMARY -> "summary.txt"
        ResultTab.TRANSLATION -> "uk.txt"
        ResultTab.ORIGINAL -> if (useProofread) "proofread.txt" else "txt"
    }
}

private val stateSaver = listSaver<DocumentViewState, Any>(
    save = { listOf(it.selectedTab.name, it.useProofread, it.searchQuery, it.currentMatchCursor,
        it.positionMs, it.speed, it.resumePlayback, it.showSearch) },
    restore = { values ->
        DocumentViewState().apply {
            select(ResultTab.valueOf(values[0] as String), values[1] as Boolean)
            searchQuery = values[2] as String
            currentMatchCursor = values[3] as Int
            positionMs = values[4] as Long
            speed = values[5] as Float
            resumePlayback = values[6] as Boolean
            showSearch = values[7] as Boolean
        }
    }
)

@Composable
fun rememberDocumentViewState(documentId: String?, version: Int?): DocumentViewState =
    rememberSaveable(documentId, version, saver = stateSaver) { DocumentViewState() }

internal fun cueAt(cues: List<TranscriptCue>, time: Long): Int {
    var lo = 0
    var hi = cues.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (cues[mid].startMs <= time) lo = mid + 1 else hi = mid
    }
    return lo - 1
}

internal data class SearchHit(val item: Int, val offset: Int)

internal fun findMatches(lines: List<String>, query: String): List<SearchHit> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()
    return buildList {
        for ((index, text) in lines.withIndex()) {
            var offset = text.indexOf(q, ignoreCase = true)
            while (offset >= 0) {
                add(SearchHit(index, offset))
                offset = text.indexOf(q, offset + q.length, ignoreCase = true)
            }
        }
    }
}

@Composable
private fun rememberMatches(
    cues: List<TranscriptCue>, summary: String?, state: DocumentViewState
): List<SearchHit> = remember(cues, summary, state.selectedTab, state.searchQuery) {
    if (state.searchQuery.isBlank()) emptyList()
    else findMatches(
        if (state.selectedTab == ResultTab.SUMMARY) summary.orEmpty().lines() else cues.map { it.text },
        state.searchQuery
    )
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
    onOutput: (format: String, action: OutputAction) -> Unit,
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
    val scope = rememberCoroutineScope()

    var showGeminiMenu by remember(doc.id) { mutableStateOf(false) }
    var showMoreMenu by remember(doc.id) { mutableStateOf(false) }
    var showExportDialog by remember(doc.id) { mutableStateOf(false) }
    var showRenameDialog by remember(doc.id) { mutableStateOf(false) }
    var renameDraft by remember(doc.title) { mutableStateOf(doc.title) }
    var showDeleteConfirm by remember(doc.id) { mutableStateOf(false) }

    val mediaUriString = remember(doc.localMediaPath, doc.sourceUri, hasPlayableMedia) {
        if (!hasPlayableMedia) null
        else if (!doc.localMediaPath.isNullOrBlank() && File(doc.localMediaPath).isFile) {
            Uri.fromFile(File(doc.localMediaPath)).toString()
        } else {
            doc.sourceUri
        }
    }

    val exoPlayer = remember(viewState, mediaUriString) {
        if (mediaUriString == null) null
        else ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.parse(mediaUriString)))
            prepare()
        }
    }

    var isPlaying by remember(exoPlayer) { mutableStateOf(false) }
    var playbackDurationMs by remember(doc.id, doc.durationMs) { mutableLongStateOf(doc.durationMs) }

    DisposableEffect(exoPlayer, viewState) {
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
        player.setPlaybackSpeed(viewState.speed)
        player.playWhenReady = viewState.resumePlayback
        if (viewState.positionMs > 0L) {
            player.seekTo(viewState.positionMs)
        }
        onDispose {
            viewState.positionMs = player.currentPosition.coerceAtLeast(0)
            viewState.resumePlayback = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(exoPlayer, viewState, isPlaying) {
        val player = exoPlayer ?: return@LaunchedEffect
        while (true) {
            viewState.positionMs = player.currentPosition.coerceAtLeast(0L)
            if (player.duration > 0L) playbackDurationMs = player.duration
            delay(if (isPlaying) 120L else 500L)
        }
    }

    val activeCueIndex = remember(cues, viewState.positionMs) { cueAt(cues, viewState.positionMs) }
    val listState = androidx.compose.runtime.key(viewState) { rememberLazyListState() }
    val summaryState = androidx.compose.runtime.key(viewState) { rememberLazyListState() }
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

    val matches = rememberMatches(displayCues, doc.summaryText, viewState)
    val currentHit = if (matches.isEmpty()) null else matches[viewState.currentMatchCursor % matches.size]
    var summaryLineTop by remember(currentHit, viewState.searchQuery, viewState.selectedTab) {
        mutableIntStateOf(0)
    }
    LaunchedEffect(currentHit, viewState.searchQuery, viewState.selectedTab, viewState.useProofread,
        viewState.scrollToMatchTrigger, summaryLineTop) {
        if (currentHit != null) {
            autoScrollEnabled = false
            if (viewState.selectedTab == ResultTab.SUMMARY) summaryState.scrollToItem(currentHit.item + 1, summaryLineTop)
            else listState.scrollToItem(currentHit.item)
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
    val keyboardVisible = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val showTabStrip = !readerOnlyMode && !keyboardVisible && (hasTranslation || hasSummary || hasProofread)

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
                            viewState.showSearch = !(viewState.showSearch || viewState.searchQuery.isNotBlank())
                            if (!viewState.showSearch) viewState.searchQuery = ""
                        }) {
                            Icon(
                                if (viewState.showSearch || viewState.searchQuery.isNotBlank()) Icons.Default.Close else Icons.Default.Search,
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
                                        onOutput(viewState.textFormat(), OutputAction.COPY)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Поділитися") },
                                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                    onClick = {
                                        showMoreMenu = false
                                        onOutput(viewState.textFormat(), OutputAction.SHARE)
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
            if (!keyboardVisible && exoPlayer != null) {
                DockedMiniPlayerBar(
                    isPlaying = isPlaying,
                    positionMs = viewState.positionMs,
                    durationMs = playbackDurationMs.coerceAtLeast(doc.durationMs).coerceAtLeast(1L),
                    speed = viewState.speed,
                    onTogglePlay = {
                        if (exoPlayer.isPlaying) {
                            exoPlayer.pause()
                        } else {
                            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                                exoPlayer.seekTo(0L)
                                viewState.positionMs = 0L
                            }
                            autoScrollEnabled = true
                            exoPlayer.play()
                        }
                    },
                    onSeek = { targetMs ->
                        exoPlayer.seekTo(targetMs)
                        viewState.positionMs = targetMs
                        autoScrollEnabled = true
                        manualSeekCounter++
                    },
                    onCycleSpeed = {
                        val next = when (viewState.speed) {
                            1.0f -> 1.25f
                            1.25f -> 1.5f
                            1.5f -> 2.0f
                            else -> 1.0f
                        }
                        viewState.speed = next
                        exoPlayer.setPlaybackSpeed(next)
                    }
                )
            } else if (!keyboardVisible) {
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

                if (viewState.showSearch || viewState.searchQuery.isNotBlank()) {
                    InlineSearchBar(
                        query = viewState.searchQuery,
                        matchCount = matches.size,
                        currentCursor = viewState.currentMatchCursor,
                        onQueryChange = {
                            viewState.searchQuery = it
                            viewState.currentMatchCursor = 0
                        },
                        onPrev = {
                            if (matches.isNotEmpty()) {
                                viewState.currentMatchCursor =
                                    (viewState.currentMatchCursor - 1 + matches.size) % matches.size
                                viewState.scrollToMatchTrigger++
                            }
                        },
                        onNext = {
                            if (matches.isNotEmpty()) {
                                viewState.currentMatchCursor = (viewState.currentMatchCursor + 1) % matches.size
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
                        onSelectTab = { viewState.select(it) },
                        onToggleProofread = { viewState.select(ResultTab.ORIGINAL, !viewState.useProofread) },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            // Main scrollable reading area — occupies maximum screen height!
            if (viewState.selectedTab == ResultTab.SUMMARY) {
                val lines = remember(doc.summaryText) { doc.summaryText.orEmpty().lines() }
                LazyColumn(
                    state = summaryState, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item {
                        Column {
                            Text("Конспект", style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.semantics { heading() })
                            doc.summaryModel?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                    itemsIndexed(lines) { index, text ->
                        val selected = currentHit?.takeIf { it.item == index }?.offset
                        var layout by remember(text) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
                        Text(
                            highlightQuery(text, viewState.searchQuery, MaterialTheme.colorScheme.secondaryContainer, selected),
                            style = MaterialTheme.typography.bodyLarge,
                            onTextLayout = { layout = it }
                        )
                        val measured = layout
                        if (selected != null && measured != null) {
                            LaunchedEffect(selected, measured) {
                                summaryLineTop = measured.getLineTop(measured.getLineForOffset(selected)).toInt()
                            }
                        }
                    }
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
                        TranscriptCueRow(
                            cue = cue,
                            isActive = isActive,
                            searchQuery = viewState.searchQuery,
                            hitOffset = currentHit?.takeIf { it.item == index }?.offset,
                            playable = exoPlayer != null,
                            isUntranslatedFallback = viewState.selectedTab == ResultTab.TRANSLATION && !translationMap.containsKey(cue.segmentId),
                            onClick = {
                                exoPlayer?.let { player ->
                                    player.seekTo(cue.startMs)
                                    viewState.positionMs = cue.startMs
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
            hasProofread = hasProofread,
            onDismiss = { showExportDialog = false },
            onExport = { fmt ->
                showExportDialog = false
                onOutput(fmt, OutputAction.SAVE)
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
    onOutput: (format: String, action: OutputAction) -> Unit,
    onRequestGemini: (GeminiOperation) -> Unit,
    modifier: Modifier = Modifier
) {
    val isRunningThisDoc = activeJob.isRunning && activeJob.documentId == doc.id
    val hasTranslation = translationMap.isNotEmpty()
    val hasProofread = proofreadMap.isNotEmpty()
    val hasSummary = !doc.summaryText.isNullOrBlank()
    val isUk = doc.detectedLanguage.equals("uk", ignoreCase = true)

    var showRenameDialog by remember(doc.id) { mutableStateOf(false) }
    var renameDraft by remember(doc.title) { mutableStateOf(doc.title) }
    var showDeleteConfirm by remember(doc.id) { mutableStateOf(false) }
    var showExportDialog by remember(doc.id) { mutableStateOf(false) }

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

    val matchingCount = rememberMatches(displayCues, doc.summaryText, viewState).size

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
                onSelectTab = { viewState.select(it) },
                onToggleProofread = { viewState.select(ResultTab.ORIGINAL, !viewState.useProofread) }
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
                        onOutput(viewState.textFormat(), OutputAction.COPY)
                    },
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Копіювати", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = {
                        onOutput(viewState.textFormat(), OutputAction.SHARE)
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
            hasProofread = hasProofread,
            onDismiss = { showExportDialog = false },
            onExport = { fmt ->
                showExportDialog = false
                onOutput(fmt, OutputAction.SAVE)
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
    hasProofread: Boolean,
    onDismiss: () -> Unit,
    onExport: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Експорт у файл (UTF-8)") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                if (hasProofread) {
                    HorizontalDivider()
                    TextButton(onClick = { onExport("proofread.txt") }, modifier = Modifier.fillMaxWidth()) {
                        Text("Виправлений текст TXT")
                    }
                    TextButton(onClick = { onExport("proofread.srt") }, modifier = Modifier.fillMaxWidth()) {
                        Text("Виправлені субтитри SRT")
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
    Column(modifier = modifier.fillMaxWidth()) {
        if (LocalDensity.current.fontScale > 1.2f) {
            var expanded by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { expanded = true }) {
                    Text(tabs.firstOrNull { it.first == selectedTab }?.second ?: "Оригінал")
                    Text(" ▾")
                }
                DropdownMenu(expanded, { expanded = false }) {
                    tabs.forEach { (tab, label) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            expanded = false
                            onSelectTab(tab)
                        })
                    }
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                tabs.forEachIndexed { idx, (tab, label) ->
                    SegmentedButton(
                        selected = selectedTab == tab,
                        onClick = { onSelectTab(tab) },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = tabs.size),
                        icon = {},
                        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        }
        if (hasProofread && selectedTab == ResultTab.ORIGINAL) {
            FilterChip(
                selected = useProofread,
                onClick = onToggleProofread,
                label = { Text("Виправлений текст") }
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
    var dragging by remember { mutableStateOf<Long?>(null) }
    val shown = dragging ?: positionMs
    val large = LocalDensity.current.fontScale > 1.2f
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant, tonalElevation = 4.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val slider = @Composable { mod: Modifier ->
                Slider(
                    value = shown.toFloat().coerceIn(0f, durationMs.toFloat()),
                    onValueChange = { dragging = it.toLong() },
                    onValueChangeFinished = {
                        dragging?.let(onSeek)
                        dragging = null
                    },
                    valueRange = 0f..durationMs.toFloat(), modifier = mod
                )
            }
            if (large) slider(Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onTogglePlay) {
                    Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Пауза" else "Відтворити")
                }
                Text(TranscriptSegmenter.formatDisplayTime(shown), style = TabularTimestampStyle)
                if (large) Spacer(Modifier.weight(1f)) else slider(Modifier.weight(1f))
                if (!large) Text(TranscriptSegmenter.formatDisplayTime(durationMs), style = TabularTimestampStyle)
                TextButton(onClick = onCycleSpeed, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(if (speed == 1.0f) "1x" else "${speed}x", style = TabularTimestampStyle)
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
            } else if (docStatus == DocumentStatus.RECORDED) {
                Text(if (activeJob.isRunning) "Дочекайтеся завершення поточного завдання."
                    else "Запис збережено. Можна розпочати розпізнавання.")
                Button(onClick = { onRetry(null) }, enabled = !activeJob.isRunning) { Text("Розпізнати") }
                OutlinedButton(onClick = onBack) { Text("До історії") }
            } else if (docStatus == DocumentStatus.PREPARING) {
                Text(doc.stageMessage ?: "У черзі", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = onBack) { Text("До історії") }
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
    hitOffset: Int?,
    playable: Boolean,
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
            .then(if (playable) Modifier.clickable(onClick = onClick) else Modifier)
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
                    text = highlightQuery(cue.text, searchQuery, MaterialTheme.colorScheme.secondaryContainer, hitOffset),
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
    highlightBg: androidx.compose.ui.graphics.Color,
    hitOffset: Int?
): AnnotatedString {
    val q = query.trim()
    if (q.isEmpty()) return AnnotatedString(text)
    val activeBg = MaterialTheme.colorScheme.tertiaryContainer
    return buildAnnotatedString {
        var start = 0
        while (start < text.length) {
            val found = text.indexOf(q, start, ignoreCase = true)
            if (found < 0) {
                append(text.substring(start))
                break
            }
            append(text.substring(start, found))
            withStyle(SpanStyle(background = if (found == hitOffset) activeBg else highlightBg, fontWeight = FontWeight.Bold)) {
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
