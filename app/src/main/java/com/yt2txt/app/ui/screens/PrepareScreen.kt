package com.yt2txt.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yt2txt.app.asr.TranscriptSegmenter
import com.yt2txt.app.service.RecordingPhase
import com.yt2txt.app.service.RecordingState
import com.yt2txt.app.ui.PrepareFileDraft
import com.yt2txt.app.ui.PrepareUrlDraft
import com.yt2txt.app.ui.components.LanguageSelectorRow
import com.yt2txt.app.ui.components.LiveLevelMeter
import com.yt2txt.app.ui.theme.TabularTimerStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrepareVoiceScreen(
    recordingState: RecordingState,
    selectedLanguage: String,
    hasMicPermission: Boolean,
    micPermissionDeniedMessage: String?,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onLanguageSelected: (String) -> Unit,
    onRequestMicAndStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    onOpenLocalFileFallback: () -> Unit
) {
    val ampHistory = remember { mutableStateListOf<Float>() }
    LaunchedEffect(recordingState.elapsedMs, recordingState.amplitude, recordingState.phase) {
        if (recordingState.phase == RecordingPhase.RECORDING) {
            ampHistory.add(recordingState.amplitude)
            if (ampHistory.size > 40) ampHistory.removeAt(0)
        } else if (recordingState.phase == RecordingPhase.IDLE) {
            ampHistory.clear()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Запис голосу", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenLocalFileFallback) {
                        Icon(Icons.Default.AudioFile, contentDescription = "Відкрити локальний файл")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Unified compact top controls
            LanguageSelectorRow(
                selectedLanguage = selectedLanguage,
                onSelect = onLanguageSelected,
                includeAuto = true
            )

            when (recordingState.phase) {
                RecordingPhase.IDLE, RecordingPhase.ERROR -> {
                    Button(
                        onClick = onRequestMicAndStart,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Почати запис", maxLines = 1, softWrap = false)
                    }
                }
                RecordingPhase.RECORDING -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledTonalButton(
                            onClick = onPause,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Пауза", maxLines = 1, softWrap = false)
                        }
                        Button(
                            onClick = onFinish,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Завершити", maxLines = 1, softWrap = false)
                        }
                        IconButton(onClick = onCancel, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Скасувати запис")
                        }
                    }
                }
                RecordingPhase.PAUSED -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledTonalButton(
                            onClick = onResume,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Далі", maxLines = 1, softWrap = false)
                        }
                        Button(
                            onClick = onFinish,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Розпізнати", maxLines = 1, softWrap = false)
                        }
                        IconButton(onClick = onCancel, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Скасувати запис")
                        }
                    }
                }
                RecordingPhase.FINISHED -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
                }
            }

            // Compact recording monitor card
            Card(
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = TranscriptSegmenter.formatDisplayTime(recordingState.elapsedMs),
                        style = TabularTimerStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = when (recordingState.phase) {
                            RecordingPhase.RECORDING -> "Йде запис (16 кГц моно)…"
                            RecordingPhase.PAUSED -> "Запис на паузі"
                            RecordingPhase.ERROR -> "Запис зупинено через помилку"
                            RecordingPhase.FINISHED -> "Завершення…"
                            RecordingPhase.IDLE -> "Готово до запису"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LiveLevelMeter(
                        history = ampHistory,
                        active = recordingState.phase == RecordingPhase.RECORDING
                    )

                    recordingState.warningMessage?.let { warn ->
                        Text(
                            text = warn,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    recordingState.errorMessage?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    if (!hasMicPermission && !micPermissionDeniedMessage.isNullOrBlank()) {
                        Text(
                            text = micPermissionDeniedMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrepareFileScreen(
    draft: PrepareFileDraft,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onChooseAnotherFile: () -> Unit,
    onLanguageSelected: (String) -> Unit,
    onStartTranscribe: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Підготовка файлу", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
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
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (draft.isImporting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(vertical = 12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                    Text("Підготовка вибраного файлу…", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                // Unified compact top controls matching PrepareUrlScreen
                LanguageSelectorRow(
                    selectedLanguage = draft.selectedLanguage,
                    onSelect = onLanguageSelected,
                    includeAuto = true
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onStartTranscribe,
                        enabled = draft.source != null,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Text("Розпізнати", maxLines = 1, softWrap = false)
                    }
                    FilledTonalButton(
                        onClick = onChooseAnotherFile,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Інший файл", maxLines = 1, softWrap = false)
                    }
                }

                draft.error?.let { err ->
                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                Card(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Вибране джерело",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = draft.source?.displayName ?: "Файл не вибрано",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        draft.source?.copiedReason?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrepareUrlScreen(
    draft: PrepareUrlDraft,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onInputChange: (String) -> Unit,
    onAppendClipboard: (String) -> Unit,
    onClearInput: () -> Unit,
    onLanguageSelected: (String) -> Unit,
    onSaveToDownloadsChange: (Boolean) -> Unit = {},
    onStartTranscribe: () -> Unit,
    onOpenLocalFileFallback: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val validCount = draft.validUrls.size

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Посилання на медіа", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenLocalFileFallback) {
                        Icon(Icons.Default.AudioFile, contentDescription = "Відкрити локальний файл")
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
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (draft.fromShareIntent) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Отримано через «Поділитися». Перевірте адресу й натисніть «Розпізнати».",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            // Compact top controls (ALWAYS visible above the keyboard!)
            LanguageSelectorRow(
                selectedLanguage = draft.selectedLanguage,
                onSelect = onLanguageSelected,
                includeAuto = true
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val canStart = draft.inputText.isNotBlank()
                val pillBg = if (canStart) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                }
                val startFg = if (canStart) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                }
                val dividerColor = if (canStart) {
                    MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.35f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                }
                val checkBg = when {
                    draft.saveMediaToDownloads && canStart -> MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.18f)
                    draft.saveMediaToDownloads -> MaterialTheme.colorScheme.primaryContainer
                    else -> androidx.compose.ui.graphics.Color.Transparent
                }
                val checkFg = when {
                    canStart -> MaterialTheme.colorScheme.onPrimary
                    draft.saveMediaToDownloads -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }

                // Compact split "Розпізнати" button with integrated "save to Downloads" checkbox (zero extra rows!)
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = pillBg,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable(enabled = canStart, onClick = onStartTranscribe)
                                .padding(horizontal = 10.dp)
                        ) {
                            Text(
                                text = if (validCount > 1) "Розпізнати ($validCount)" else "Розпізнати",
                                style = MaterialTheme.typography.labelLarge,
                                color = startFg,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .padding(vertical = 10.dp)
                                .background(dividerColor)
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .fillMaxHeight()
                                .background(checkBg)
                                .semantics {
                                    stateDescription = if (draft.saveMediaToDownloads) {
                                        "Також зберігати відео/аудіо в Завантаження"
                                    } else {
                                        "Лише розпізнавати текст"
                                    }
                                }
                                .toggleable(
                                    value = draft.saveMediaToDownloads,
                                    role = Role.Checkbox,
                                    onValueChange = onSaveToDownloadsChange
                                )
                                .padding(horizontal = 10.dp)
                        ) {
                            Icon(
                                imageVector = if (draft.saveMediaToDownloads) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                                contentDescription = "Також завантажити відео або аудіо в Завантаження",
                                tint = checkFg,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                tint = checkFg,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Explicit user-initiated paste: appends clipboard URL(s) on a new line for easy batch entry!
                FilledTonalButton(
                    onClick = {
                        val clip = clipboard.getText()?.text.orEmpty()
                        if (clip.isNotBlank()) {
                            onAppendClipboard(clip)
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Вставити", maxLines = 1, softWrap = false)
                }

                if (draft.inputText.isNotBlank()) {
                    IconButton(
                        onClick = onClearInput,
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Очистити список посилань")
                    }
                }
            }

            // Live status / validation summary
            val statusError = draft.validationError ?: draft.lineErrors.firstOrNull()
            val saveSuffix = if (draft.saveMediaToDownloads) " + збереження у «Завантаження»" else ""
            if (statusError != null) {
                Text(
                    text = statusError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (validCount > 0) {
                val firstUrl = draft.validUrls[0]
                val kindLabel = when {
                    firstUrl.isYouTube -> "YouTube"
                    com.yt2txt.app.network.UrlValidator.isKnownExtractorUrl(firstUrl.normalizedUrl) -> "yt-dlp"
                    else -> "HTTPS / yt-dlp"
                }
                Text(
                    text = if (validCount == 1) {
                        "Готово 1 посилання ($kindLabel)$saveSuffix."
                    } else {
                        "Черга з $validCount посилань$saveSuffix — будуть оброблені послідовно."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Text(
                    text = if (draft.saveMediaToDownloads) {
                        "Чекбокс ⬇ увімкнено: відео/аудіо також збережеться у «Завантаження». Вставте посилання через Enter."
                    } else {
                        "Вставте одне або кілька посилань (YouTube, TikTok, веб-відео, аудіо) — кожне з нового рядка (Enter)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (draft.saveMediaToDownloads) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Multi-line batch URL text field: guaranteed >= 200dp tall so IME keyboard never collapses it to 1 line
            OutlinedTextField(
                value = draft.inputText,
                onValueChange = onInputChange,
                label = { Text("Посилання на відео або аудіо (через Enter)") },
                placeholder = { Text("https://youtu.be/...\nhttps://vt.tiktok.com/...\nhttps://example.com/audio.mp3") },
                isError = statusError != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp, max = 380.dp),
                minLines = 6,
                maxLines = 14
            )
        }
    }
}
