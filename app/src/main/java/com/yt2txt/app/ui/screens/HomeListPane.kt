package com.yt2txt.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.ViewSidebar
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yt2txt.app.asr.TranscriptSegmenter
import com.yt2txt.app.data.db.TranscriptDocumentEntity
import com.yt2txt.app.ui.components.StatusBadge
import com.yt2txt.app.ui.components.languageDisplayLabel
import com.yt2txt.app.ui.theme.FoldableLayoutMode
import com.yt2txt.app.ui.theme.TabularTimestampStyle
import com.yt2txt.app.worker.ActiveJobUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeListPane(
    documents: List<TranscriptDocumentEntity>,
    selectedDocumentId: String?,
    searchQuery: String,
    activeJob: ActiveJobUiState,
    layoutMode: FoldableLayoutMode,
    isDualPaneActive: Boolean,
    onSearchChange: (String) -> Unit,
    onCycleLayoutMode: () -> Unit,
    onOpenSettings: () -> Unit,
    onSelectDocument: (String) -> Unit,
    onRecordVoice: () -> Unit,
    onOpenFile: () -> Unit,
    onPasteUrl: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var showNewSheet by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Записи",
                        modifier = Modifier.semantics { heading() }
                    )
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (showSearch) {
                                showSearch = false
                                onSearchChange("")
                            } else {
                                showSearch = true
                            }
                        }
                    ) {
                        Icon(
                            imageVector = if (showSearch) Icons.Default.Close else Icons.Default.Search,
                            contentDescription = if (showSearch) "Закрити пошук" else "Пошук по записах"
                        )
                    }
                    IconButton(onClick = onCycleLayoutMode) {
                        Icon(
                            imageVector = if (isDualPaneActive) Icons.Default.ViewSidebar else Icons.Default.ViewAgenda,
                            contentDescription = when (layoutMode) {
                                FoldableLayoutMode.AUTO -> "Режим екрана: Авто (Pixel Fold)"
                                FoldableLayoutMode.COMPACT_SINGLE -> "Режим екрана: Складений (одна панель)"
                                FoldableLayoutMode.FOLD_DUAL_PANE -> "Режим екрана: Розкладений (дві панелі)"
                            }
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Налаштування"
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            if (documents.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { showNewSheet = true },
                    icon = { Icon(Icons.Default.Add, contentDescription = null) },
                    text = { Text("Нова розшифровка") }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (showSearch) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text("Пошук за назвою або текстом…") },
                    singleLine = true,
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChange("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Очистити пошук")
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }

            if (activeJob.isRunning && activeJob.documentId != null) {
                ActiveJobBanner(
                    job = activeJob,
                    onClick = { onSelectDocument(activeJob.documentId) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            if (documents.isEmpty() && searchQuery.isBlank()) {
                EmptyHomeState(
                    onRecordVoice = onRecordVoice,
                    onOpenFile = onOpenFile,
                    onPasteUrl = onPasteUrl,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp)
                )
            } else if (documents.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "За запитом «$searchQuery» нічого не знайдено.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(documents, key = { it.id }) { doc ->
                        DocumentListCard(
                            doc = doc,
                            selected = isDualPaneActive && doc.id == selectedDocumentId,
                            onClick = { onSelectDocument(doc.id) }
                        )
                    }
                }
            }
        }
    }

    if (showNewSheet) {
        ModalBottomSheet(onDismissRequest = { showNewSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 28.dp)
            ) {
                Text(
                    text = "Нова розшифровка",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                )
                SheetActionRow(
                    icon = Icons.Default.Mic,
                    title = "Записати голос",
                    subtitle = "Офлайн-запис із мікрофона, пауза й миттєве розпізнавання TinyASR",
                    onClick = {
                        showNewSheet = false
                        onRecordVoice()
                    }
                )
                SheetActionRow(
                    icon = Icons.Default.AudioFile,
                    title = "Відкрити файл",
                    subtitle = "Аудіо або відео з пристрою (WAV, MP3, M4A, MP4, WebM)",
                    onClick = {
                        showNewSheet = false
                        onOpenFile()
                    }
                )
                SheetActionRow(
                    icon = Icons.Default.Link,
                    title = "Вставити посилання",
                    subtitle = "Прямий HTTPS-файл або відкрите відео з YouTube",
                    onClick = {
                        showNewSheet = false
                        onPasteUrl()
                    }
                )
            }
        }
    }
}

@Composable
private fun ActiveJobBanner(
    job: ActiveJobUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = job.title.ifBlank { "Активна задача" },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = job.stageLabel.ifBlank { "Виконання…" },
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (job.progress != null) {
                LinearProgressIndicator(
                    progress = { job.progress },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun EmptyHomeState(
    onRecordVoice: () -> Unit,
    onOpenFile: () -> Unit,
    onPasteUrl: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        contentPadding = PaddingValues(vertical = 24.dp)
    ) {
        item {
            Text(
                text = "Офлайн-розшифровка мовлення",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "TinyASR працює повністю на пристрої без ключа й інтернету (українська, англійська, російська). Переклад через Gemini вмикається лише за вашим запитом.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
        item {
            PrimarySourceActionCard(
                icon = Icons.Default.Mic,
                title = "Записати голос",
                description = "Запис з мікрофона з живим рівнем сигналу та паузою",
                onClick = onRecordVoice
            )
        }
        item {
            PrimarySourceActionCard(
                icon = Icons.Default.AudioFile,
                title = "Відкрити файл",
                description = "Локальне аудіо або відео (WAV, MP3, M4A, MP4, WebM)",
                onClick = onOpenFile
            )
        }
        item {
            PrimarySourceActionCard(
                icon = Icons.Default.Link,
                title = "Вставити посилання",
                description = "Прямий HTTPS медіафайл або відео YouTube",
                onClick = onPasteUrl
            )
        }
    }
}

@Composable
private fun PrimarySourceActionCard(
    icon: ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit
) {
    OutlinedCard(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null)
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DocumentListCard(
    doc: TranscriptDocumentEntity,
    selected: Boolean,
    onClick: () -> Unit
) {
    val border = if (selected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        border = border,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = doc.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                StatusBadge(doc.status)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val langCode = doc.detectedLanguage ?: doc.requestedLanguage
                Text(
                    text = languageDisplayLabel(langCode),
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
                if (doc.translationStatus == "COMPLETED") {
                    Text(
                        text = "• UK переклад",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
            val line = doc.stageMessage?.takeIf { it.isNotBlank() }
                ?: doc.previewLine.takeIf { it.isNotBlank() }
                ?: doc.errorMessage.orEmpty()
            if (line.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    ListItem(
        headlineContent = { Text(title, style = MaterialTheme.typography.titleMedium) },
        supportingContent = { Text(subtitle, style = MaterialTheme.typography.bodyMedium) },
        leadingContent = {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick)
    )
}
