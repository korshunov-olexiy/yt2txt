package com.yt2txt.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.yt2txt.app.asr.TranscriptSegmenter
import com.yt2txt.app.service.RecordingPhase
import com.yt2txt.app.service.RecordingState
import com.yt2txt.app.ui.PrepareFileDraft
import com.yt2txt.app.ui.PrepareUrlDraft
import com.yt2txt.app.ui.components.LanguageSelectorRow
import com.yt2txt.app.ui.components.LiveLevelMeter
import com.yt2txt.app.ui.theme.TabularTimerStyle

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
            Text(
                text = "Мова розпізнавання",
                style = MaterialTheme.typography.titleMedium
            )
            LanguageSelectorRow(
                selectedLanguage = selectedLanguage,
                onSelect = onLanguageSelected,
                includeAuto = true
            )

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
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
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LiveLevelMeter(
                        history = ampHistory,
                        active = recordingState.phase == RecordingPhase.RECORDING
                    )

                    recordingState.warningMessage?.let { warn ->
                        Text(
                            text = warn,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    recordingState.errorMessage?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    if (!hasMicPermission && !micPermissionDeniedMessage.isNullOrBlank()) {
                        Text(
                            text = micPermissionDeniedMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        OutlinedButton(
                            onClick = onOpenLocalFileFallback,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.AudioFile, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Відкрити локальний файл")
                        }
                    }
                }
            }

            when (recordingState.phase) {
                RecordingPhase.IDLE, RecordingPhase.ERROR -> {
                    Button(
                        onClick = onRequestMicAndStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                    ) {
                        Icon(Icons.Default.Mic, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Почати запис")
                    }
                }
                RecordingPhase.RECORDING -> {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onPause,
                            modifier = Modifier.heightIn(min = 52.dp)
                        ) {
                            Icon(Icons.Default.Pause, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Пауза", maxLines = 1, softWrap = false)
                        }
                        Button(
                            onClick = onFinish,
                            modifier = Modifier.heightIn(min = 52.dp)
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Завершити", maxLines = 1, softWrap = false)
                        }
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Скасувати запис", maxLines = 1, softWrap = false)
                    }
                }
                RecordingPhase.PAUSED -> {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onResume,
                            modifier = Modifier.heightIn(min = 52.dp)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Продовжити", maxLines = 1, softWrap = false)
                        }
                        Button(
                            onClick = onFinish,
                            modifier = Modifier.heightIn(min = 52.dp)
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Розпізнати", maxLines = 1, softWrap = false)
                        }
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Скасувати запис", maxLines = 1, softWrap = false)
                    }
                }
                RecordingPhase.FINISHED -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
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
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (draft.isImporting) {
                CircularProgressIndicator()
                Text("Підготовка вибраного файлу…", style = MaterialTheme.typography.bodyLarge)
            } else {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Джерело", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(
                            text = draft.source?.displayName ?: "Файл не вибрано",
                            style = MaterialTheme.typography.titleMedium
                        )
                        draft.source?.copiedReason?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                draft.error?.let { err ->
                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }

                Text("Мова запису", style = MaterialTheme.typography.titleMedium)
                LanguageSelectorRow(
                    selectedLanguage = draft.selectedLanguage,
                    onSelect = onLanguageSelected,
                    includeAuto = true
                )

                Button(
                    onClick = onStartTranscribe,
                    enabled = draft.source != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                ) {
                    Text("Розпізнати")
                }

                OutlinedButton(
                    onClick = onChooseAnotherFile,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text("Вибрати інший файл")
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
    onLanguageSelected: (String) -> Unit,
    onStartTranscribe: () -> Unit,
    onOpenLocalFileFallback: () -> Unit
) {
    val clipboard = LocalClipboardManager.current

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = { Text("Посилання на медіа", modifier = Modifier.semantics { heading() }) },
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
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (draft.fromShareIntent) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Посилання отримано через «Поділитися». Перевірте адресу й натисніть «Розпізнати» для підтвердження.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            OutlinedTextField(
                value = draft.inputText,
                onValueChange = onInputChange,
                label = { Text("HTTPS-посилання або YouTube") },
                placeholder = { Text("https://youtu.be/... або https://.../audio.mp3") },
                isError = draft.validationError != null,
                supportingText = {
                    draft.validationError?.let { Text(it) }
                        ?: Text("Підтримуються прямі HTTPS-файли та відкриті відео YouTube без плейлистів і DRM.")
                },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2
            )

            // Paste happens ONLY on explicit user button click (never auto-reads clipboard)
            FilledTonalButton(
                onClick = {
                    val clip = clipboard.getText()?.text.orEmpty()
                    if (clip.isNotBlank()) {
                        onInputChange(clip)
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.ContentPaste, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Вставити з буфера")
            }

            if (!draft.extractedPreviewUrl.isNullOrBlank()) {
                Text(
                    text = "Виявлене посилання: ${draft.extractedPreviewUrl}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Text("Мова запису", style = MaterialTheme.typography.titleMedium)
            LanguageSelectorRow(
                selectedLanguage = draft.selectedLanguage,
                onSelect = onLanguageSelected,
                includeAuto = true
            )

            Button(
                onClick = onStartTranscribe,
                enabled = draft.inputText.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
            ) {
                Text("Розпізнати")
            }

            OutlinedButton(
                onClick = onOpenLocalFileFallback,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text("Або відкрити локальний файл")
            }
        }
    }
}
