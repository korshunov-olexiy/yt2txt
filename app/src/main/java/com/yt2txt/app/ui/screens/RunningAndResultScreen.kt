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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import com.yt2txt.app.ui.PendingGeminiConsent
import com.yt2txt.app.ui.components.LanguageSelectorRow
import com.yt2txt.app.ui.components.StatusBadge
import com.yt2txt.app.ui.components.languageDisplayLabel
import com.yt2txt.app.ui.theme.TabularTimestampStyle
import com.yt2txt.app.worker.ActiveJobUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private enum class ResultTab {
    ORIGINAL,
    TRANSLATION,
    SUMMARY
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DocumentDetailScreen(
    doc: TranscriptDocumentEntity,
    cues: List<TranscriptCue>,
    translationMap: Map<Int, String>,
    proofreadMap: Map<Int, String>,
    activeJob: ActiveJobUiState,
    hasPlayableMedia: Boolean,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onCancelJob: () -> Unit,
    onRetry: (manualLang: String?) -> Unit,
    onDismissError: () -> Unit,
    onRename: (String) -> Unit,
    onDeleteLocalMediaOnly: () -> Unit,
    onDeleteDocument: () -> Unit,
    onExport: (format: String) -> Unit,
    onShare: (title: String, text: String) -> Unit,
    onRequestGemini: (GeminiOperation) -> Unit,
    onOpenLocalFileFallback: () -> Unit
) {
    val isRunningThisDoc = activeJob.isRunning && activeJob.documentId == doc.id
    val docStatus = runCatching { DocumentStatus.valueOf(doc.status) }.getOrDefault(DocumentStatus.FAILED)

    // Show Execution screen if no transcript exists yet (running, failed, cancelled, or manual language needed)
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
            onOpenLocalFileFallback = onOpenLocalFileFallback
        )
        return
    }

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var selectedTab by rememberSaveable(doc.id) { mutableStateOf(ResultTab.ORIGINAL) }
    var useProofread by rememberSaveable(doc.id) { mutableStateOf(false) }
    var showSearch by rememberSaveable(doc.id) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(doc.id) { mutableStateOf("") }
    var currentMatchCursor by rememberSaveable(doc.id) { mutableIntStateOf(0) }

    var showExportMenu by remember { mutableStateOf(false) }
    var showGeminiMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameDraft by remember(doc.title) { mutableStateOf(doc.title) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    // Media3 ExoPlayer synchronized with transcript cues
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

    // Smoothly follow active cue whenever audio plays, transitions timestamps, or user seeks slider
    LaunchedEffect(activeCueIndex, autoScrollEnabled, isPlaying, selectedTab, manualSeekCounter) {
        val shouldFollow = isPlaying || manualSeekCounter > 0
        if (autoScrollEnabled && shouldFollow && activeCueIndex >= 0 && selectedTab != ResultTab.SUMMARY) {
            val viewportHeight = listState.layoutInfo.viewportSize.height
            val topOffset = if (activeCueIndex > 0 && viewportHeight > 0) -(viewportHeight / 4) else 0
            listState.animateScrollToItem(index = activeCueIndex, scrollOffset = topOffset)
        }
    }

    val displayCues = remember(cues, translationMap, proofreadMap, selectedTab, useProofread) {
        cues.map { cue ->
            val text = when (selectedTab) {
                ResultTab.TRANSLATION -> translationMap[cue.segmentId] ?: cue.text
                ResultTab.ORIGINAL -> if (useProofread) (proofreadMap[cue.segmentId] ?: cue.text) else cue.text
                ResultTab.SUMMARY -> cue.text
            }
            cue.copy(text = text)
        }
    }

    val matchingIndices = remember(displayCues, searchQuery) {
        if (searchQuery.isBlank()) emptyList()
        else {
            val q = searchQuery.trim().lowercase()
            displayCues.mapIndexedNotNull { idx, cue ->
                if (cue.text.lowercase().contains(q)) idx else null
            }
        }
    }

    val hasTranslation = translationMap.isNotEmpty()
    val hasProofread = proofreadMap.isNotEmpty()
    val hasSummary = !doc.summaryText.isNullOrBlank()

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = doc.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() }
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = languageDisplayLabel(doc.detectedLanguage ?: doc.requestedLanguage),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (doc.durationMs > 0L) {
                                Text(
                                    text = TranscriptSegmenter.formatDisplayTime(doc.durationMs),
                                    style = TabularTimestampStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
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
                        if (!showSearch) searchQuery = ""
                    }) {
                        Icon(
                            if (showSearch) Icons.Default.Close else Icons.Default.Search,
                            contentDescription = "Пошук по тексту"
                        )
                    }
                    Box {
                        IconButton(onClick = { showMoreMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Ще дії")
                        }
                        DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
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
        },
        floatingActionButton = {
            if (!autoScrollEnabled && activeCueIndex >= 0 && selectedTab != ResultTab.SUMMARY && exoPlayer != null) {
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
            // Active Gemini background progress bar (e.g. "Переклад 5 із 31")
            if (isRunningThisDoc) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = activeJob.stageLabel.ifBlank { "Обробка Gemini…" },
                                style = MaterialTheme.typography.titleSmall
                            )
                            TextButton(onClick = onCancelJob) { Text("Скасувати") }
                        }
                        if (activeJob.progress != null) {
                            LinearProgressIndicator(
                                progress = { activeJob.progress },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }

            // Partial translation / error banner (original always remains available!)
            if (!isRunningThisDoc && !doc.errorMessage.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = doc.errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onDismissError,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Закрити повідомлення про помилку"
                                )
                            }
                        }
                        if (doc.translationStatus == "PARTIAL") {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Частковий переклад: ${translationMap.size} із ${cues.size} сегментів збережено. Повторний запуск продовжить без повторної обробки готових блоків.",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }

            // In-document search bar
            if (showSearch) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = {
                            searchQuery = it
                            currentMatchCursor = 0
                        },
                        placeholder = { Text("Знайти у тексті…") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    if (matchingIndices.isNotEmpty()) {
                        Text(
                            text = "${(currentMatchCursor % matchingIndices.size) + 1}/${matchingIndices.size}",
                            style = TabularTimestampStyle
                        )
                        IconButton(onClick = {
                            currentMatchCursor = (currentMatchCursor - 1 + matchingIndices.size) % matchingIndices.size
                            scope.launch { listState.animateScrollToItem(matchingIndices[currentMatchCursor]) }
                        }) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Попередній збіг")
                        }
                        IconButton(onClick = {
                            currentMatchCursor = (currentMatchCursor + 1) % matchingIndices.size
                            scope.launch { listState.animateScrollToItem(matchingIndices[currentMatchCursor]) }
                        }) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Наступний збіг")
                        }
                    }
                }
            }

            // Mode switcher: Оригінал / Переклад (+ Конспект if created)
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = selectedTab == ResultTab.ORIGINAL,
                    onClick = { selectedTab = ResultTab.ORIGINAL },
                    label = { Text("Оригінал", maxLines = 1, softWrap = false) },
                    modifier = Modifier.heightIn(min = 44.dp)
                )
                FilterChip(
                    selected = selectedTab == ResultTab.TRANSLATION,
                    onClick = { selectedTab = ResultTab.TRANSLATION },
                    enabled = hasTranslation,
                    label = {
                        val suffix = if (doc.translationStatus == "PARTIAL") " (${translationMap.size}/${cues.size})" else ""
                        Text("Переклад$suffix", maxLines = 1, softWrap = false)
                    },
                    modifier = Modifier.heightIn(min = 44.dp)
                )
                if (hasSummary) {
                    FilterChip(
                        selected = selectedTab == ResultTab.SUMMARY,
                        onClick = { selectedTab = ResultTab.SUMMARY },
                        label = { Text("Конспект", maxLines = 1, softWrap = false) },
                        modifier = Modifier.heightIn(min = 44.dp)
                    )
                }
                if (hasProofread && selectedTab == ResultTab.ORIGINAL) {
                    FilterChip(
                        selected = useProofread,
                        onClick = { useProofread = !useProofread },
                        label = { Text("Виправлений", maxLines = 1, softWrap = false) },
                        modifier = Modifier.heightIn(min = 44.dp)
                    )
                }
            }

            // Action toolbar: Копіювати, Поділитися, Експорт, Gemini
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AssistChip(
                    onClick = {
                        val text = when (selectedTab) {
                            ResultTab.SUMMARY -> doc.summaryText.orEmpty()
                            else -> TranscriptSegmenter.exportTxt(displayCues)
                        }
                        clipboard.setText(AnnotatedString(text))
                    },
                    label = { Text("Копіювати", maxLines = 1, softWrap = false) },
                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
                AssistChip(
                    onClick = {
                        val text = when (selectedTab) {
                            ResultTab.SUMMARY -> doc.summaryText.orEmpty()
                            else -> TranscriptSegmenter.exportTxt(displayCues)
                        }
                        onShare(doc.title, text)
                    },
                    label = { Text("Поділитися", maxLines = 1, softWrap = false) },
                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
                Box {
                    AssistChip(
                        onClick = { showExportMenu = true },
                        label = { Text("Експорт", maxLines = 1, softWrap = false) },
                        leadingIcon = { Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    )
                    DropdownMenu(expanded = showExportMenu, onDismissRequest = { showExportMenu = false }) {
                        DropdownMenuItem(text = { Text("Оригінал TXT") }, onClick = { showExportMenu = false; onExport("txt") })
                        DropdownMenuItem(text = { Text("Оригінал SRT") }, onClick = { showExportMenu = false; onExport("srt") })
                        DropdownMenuItem(text = { Text("Оригінал JSON (yt2txt)") }, onClick = { showExportMenu = false; onExport("json") })
                        if (hasTranslation) {
                            DropdownMenuItem(text = { Text("Переклад .uk.txt") }, onClick = { showExportMenu = false; onExport("uk.txt") })
                            DropdownMenuItem(text = { Text("Переклад .uk.srt") }, onClick = { showExportMenu = false; onExport("uk.srt") })
                        }
                        if (hasSummary) {
                            DropdownMenuItem(text = { Text("Конспект TXT") }, onClick = { showExportMenu = false; onExport("summary.txt") })
                        }
                    }
                }
                Box {
                    AssistChip(
                        onClick = { showGeminiMenu = true },
                        enabled = !isRunningThisDoc,
                        label = { Text("Gemini", maxLines = 1, softWrap = false) },
                        leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    )
                    DropdownMenu(expanded = showGeminiMenu, onDismissRequest = { showGeminiMenu = false }) {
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
                                showGeminiMenu = false
                                onRequestGemini(GeminiOperation.TRANSLATE_UK)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Пунктуація та виправлення") },
                            onClick = {
                                showGeminiMenu = false
                                onRequestGemini(GeminiOperation.PROOFREAD)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Зробити конспект") },
                            onClick = {
                                showGeminiMenu = false
                                onRequestGemini(GeminiOperation.SUMMARY)
                            }
                        )
                    }
                }
            }

            // Compact audio player OR source-unavailable notice
            if (exoPlayer != null) {
                CompactPlayerBar(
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
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = doc.localMediaNote
                            ?: "Вихідний аудіофайл недоступний або видалений, але текст розшифровки повністю збережено.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Main content area: Summary OR synced interactive transcript list
            if (selectedTab == ResultTab.SUMMARY) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Конспект",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() }
                    )
                    if (!doc.summaryModel.isNullOrBlank()) {
                        Text(
                            text = "Створено моделлю: ${doc.summaryModel}",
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
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 84.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(displayCues, key = { _, cue -> cue.segmentId }) { index, cue ->
                        val isActive = index == activeCueIndex && exoPlayer != null
                        val isSearchHit = index in matchingIndices
                        TranscriptCueRow(
                            cue = cue,
                            isActive = isActive,
                            searchQuery = if (isSearchHit) searchQuery else "",
                            isUntranslatedFallback = selectedTab == ResultTab.TRANSLATION && !translationMap.containsKey(cue.segmentId),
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
    onOpenLocalFileFallback: () -> Unit
) {
    var manualLang by rememberSaveable(doc.id) { mutableStateOf("uk") }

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
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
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
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Етап не завершено", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = doc.errorMessage ?: "Обробку зупинено.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Button(
                    onClick = { onRetry(null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Повторити невдалий етап")
                }
                if (!doc.sourceUrl.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = onOpenLocalFileFallback,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text("Відкрити локальний файл замість посилання")
                    }
                }
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text("Повернутися до історії")
                }
            }
        }
    }
}

@Composable
private fun CompactPlayerBar(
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
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onTogglePlay, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Пауза" else "Відтворити"
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Slider(
                    value = positionMs.toFloat().coerceIn(0f, durationMs.toFloat()),
                    onValueChange = { onSeek(it.toLong()) },
                    valueRange = 0f..durationMs.toFloat()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(TranscriptSegmenter.formatDisplayTime(positionMs), style = TabularTimestampStyle)
                    Text(TranscriptSegmenter.formatDisplayTime(durationMs), style = TabularTimestampStyle)
                }
            }
            TextButton(onClick = onCycleSpeed) {
                Text("${speed}x", style = TabularTimestampStyle)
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
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = TranscriptSegmenter.formatDisplayTime(cue.startMs),
                style = TabularTimestampStyle,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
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
    onDismiss: () -> Unit,
    onConfirm: (freeTierConfirmed: Boolean, dataConsentAccepted: Boolean) -> Unit
) {
    var freeTierChecked by remember(pending) { mutableStateOf(alreadyConfirmedFreeTierInSession) }
    var dataConsentChecked by remember(pending) { mutableStateOf(false) }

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
                    text = "Як перевірити тариф ключа: відкрийте Google AI Studio → Projects (https://aistudio.google.com/projects) та переконайтеся, що Billing Tier саме проєкту цього ключа — Free. Ручне підтвердження не гарантує нульову вартість, якщо у проєкті ввімкнено білінг.",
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
                        text = "Я погоджуюся передати текст цього документа до Google Gemini API.",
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
