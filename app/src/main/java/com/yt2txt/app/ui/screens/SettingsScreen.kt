package com.yt2txt.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yt2txt.app.gemini.GeminiModelInfo
import com.yt2txt.app.network.YtDlpUpdateChannel
import com.yt2txt.app.ui.GeminiSettingsUiState
import com.yt2txt.app.ui.YtDlpUiState
import com.yt2txt.app.ui.components.CompactSegmentedOptionRow
import com.yt2txt.app.ui.theme.TabularTimestampStyle
import com.yt2txt.app.ui.theme.ThemePreference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: GeminiSettingsUiState,
    ytDlpState: YtDlpUiState,
    themePreference: ThemePreference,
    canInstallPackages: Boolean = true,
    onRequestInstallPermission: () -> Unit = {},
    onBack: () -> Unit,
    onThemeChange: (ThemePreference) -> Unit,
    onYtDlpChannelChange: (YtDlpUpdateChannel) -> Unit,
    onUpdateYtDlp: () -> Unit,
    onKeyInputChange: (String) -> Unit,
    onVerifyAndRefresh: (useEnteredKey: Boolean) -> Unit,
    onDeleteKey: () -> Unit,
    onCancelKeyEdit: () -> Unit,
    onModelSearchChange: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onDataConsentChange: (Boolean) -> Unit,
    onFreeTierConfirmedChange: (Boolean) -> Unit
) {
    var showKeyPlain by androidx.compose.runtime.remember { mutableStateOf(false) }
    var replacingKey by rememberSaveable { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(state.hasKey, state.isLoading, state.keyInput, state.errorMessage) {
        if (!state.isLoading && state.keyInput.isBlank() && state.errorMessage == null) {
            showKeyPlain = false
            if (state.hasKey) replacingKey = false
        }
    }

    val filteredModels = state.models.filter { m ->
        val q = state.searchQuery.trim().lowercase()
        q.isEmpty() ||
            m.displayName.lowercase().contains(q) ||
            m.name.lowercase().contains(q) ||
            m.modelId.lowercase().contains(q)
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (state.returnDocumentId != null) "Налаштування → Gemini" else "Налаштування",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() }
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Unified compact Theme card
            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Тема оформлення",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.semantics { heading() }
                        )
                        CompactSegmentedOptionRow(
                            options = listOf(
                                ThemePreference.SYSTEM to "Системна",
                                ThemePreference.LIGHT to "Світла",
                                ThemePreference.DARK to "Темна"
                            ),
                            selected = themePreference,
                            onSelect = onThemeChange
                        )
                    }
                }
            }

            // Unified compact App Update permission card
            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Оновлення застосунку (APK)",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.semantics { heading() }
                        )
                        if (canInstallPackages) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Дозвіл на встановлення оновлень надано",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            OutlinedButton(
                                onClick = onRequestInstallPermission,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                            ) {
                                Text("Керувати дозволом", maxLines = 1, softWrap = false)
                            }
                        } else {
                            Text(
                                text = "Дозвіл на встановлення з невідомих джерел не надано. Без нього оновлення просто завантажуватимуться у каталог «Завантаження».",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = onRequestInstallPermission,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Надати дозвіл", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }

            // Unified compact yt-dlp card
            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Завантаження відео (yt-dlp)",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.semantics { heading() }
                            )
                            Text(
                                text = "Версія: " + when {
                                    ytDlpState.isLoadingVersion -> "перевірка…"
                                    !ytDlpState.version.isNullOrBlank() -> ytDlpState.version
                                    else -> "вбудовано"
                                },
                                style = TabularTimestampStyle,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CompactSegmentedOptionRow(
                                options = listOf(
                                    YtDlpUpdateChannel.STABLE to "Stable",
                                    YtDlpUpdateChannel.NIGHTLY to "Nightly"
                                ),
                                selected = ytDlpState.channel,
                                onSelect = onYtDlpChannelChange,
                                enabled = !ytDlpState.isUpdating,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = onUpdateYtDlp,
                                enabled = !ytDlpState.isUpdating,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                if (ytDlpState.isUpdating) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                } else {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Оновити", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                        ytDlpState.statusMessage?.let { msg ->
                            Text(text = msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                        }
                        ytDlpState.errorMessage?.let { err ->
                            Text(text = err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            // Unified compact Gemini Free Tier card
            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Gemini API (Free Tier)",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.semantics { heading() }
                            )
                            Text(
                                text = "Каталог чинний до ${state.catalogValidUntil}",
                                style = TabularTimestampStyle,
                                color = if (state.catalogIsStale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = "Перевірте Free Tier у aistudio.google.com/projects. Передається лише текст сегментів; на Free Tier Google може використовувати його для покращення сервісів.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onDataConsentChange(!state.dataConsentAccepted) }
                        ) {
                            Checkbox(checked = state.dataConsentAccepted, onCheckedChange = onDataConsentChange)
                            Text(
                                text = "Погоджуюся передавати тексти до Google Gemini API (для всіх записів)",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onFreeTierConfirmedChange(!state.freeTierConfirmedInSession) }
                        ) {
                            Checkbox(checked = state.freeTierConfirmedInSession, onCheckedChange = onFreeTierConfirmedChange)
                            Text(
                                text = "Підтверджую Free Tier проєкту ключа (діє для всіх сеансів)",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        if (state.hasKey && !replacingKey) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Ключ збережено (Android Keystore)",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { onVerifyAndRefresh(false) },
                                    enabled = !state.isLoading,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Оновити", maxLines = 1, softWrap = false)
                                }
                                FilledTonalButton(
                                    onClick = { replacingKey = true },
                                    enabled = !state.isLoading,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Замінити", maxLines = 1, softWrap = false)
                                }
                                IconButton(
                                    onClick = {
                                        replacingKey = false
                                        onDeleteKey()
                                    },
                                    enabled = !state.isLoading,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Видалити ключ і скинути кеш",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = state.keyInput,
                                onValueChange = onKeyInputChange,
                                label = { Text(if (replacingKey) "Новий API-ключ Gemini" else "API-ключ Gemini") },
                                placeholder = { Text("AIza…") },
                                singleLine = true,
                                visualTransformation = if (showKeyPlain) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showKeyPlain = !showKeyPlain }) {
                                        Icon(
                                            imageVector = if (showKeyPlain) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (showKeyPlain) "Приховати ключ" else "Показати ключ"
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        showKeyPlain = false
                                        onVerifyAndRefresh(true)
                                    },
                                    enabled = !state.isLoading && state.keyInput.isNotBlank(),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text("Перевірити й оновити", maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
                                }
                                if (replacingKey) {
                                    OutlinedButton(
                                        onClick = {
                                            onCancelKeyEdit()
                                            showKeyPlain = false
                                            replacingKey = false
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text("Скасувати", maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (state.isLoading) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Завантаження моделей Gemini…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            state.errorMessage?.let { err ->
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(err, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            state.infoMessage?.let { info ->
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(info, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            // Models search & status header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Моделі Free Tier (${filteredModels.size})",
                        style = MaterialTheme.typography.titleSmall
                    )
                    if (state.updatedAtMs != null) {
                        val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
                        val tag = if (state.isFromCache) "Кеш • " else ""
                        Text(
                            text = "$tag${fmt.format(Date(state.updatedAtMs))}",
                            style = TabularTimestampStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = onModelSearchChange,
                    placeholder = { Text("Пошук моделі…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (filteredModels.isEmpty() && !state.isLoading) {
                item {
                    Text(
                        text = if (state.hasKey) {
                            "Натисніть «Оновити», щоб завантажити каталог моделей Gemini."
                        } else {
                            "Введіть API-ключ Gemini і натисніть «Перевірити й оновити»."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(filteredModels, key = { it.name }) { model ->
                    GeminiModelCard(
                        model = model,
                        selected = model.name == state.selectedModelName,
                        onSelect = { onSelectModel(model.name) }
                    )
                }
            }

            if (state.returnDocumentId != null && !state.selectedModelName.isNullOrBlank()) {
                item {
                    Button(
                        onClick = onBack,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text("Повернутися до документа", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun GeminiModelCard(
    model: GeminiModelInfo,
    selected: Boolean,
    onSelect: () -> Unit
) {
    val border = if (selected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }
    Card(
        shape = RoundedCornerShape(12.dp),
        border = border,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = selected, onClick = onSelect)
            Spacer(Modifier.width(6.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = model.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = model.name,
                    style = TabularTimestampStyle,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Вхід: ${formatTokens(model.inputTokenLimit)} • Вихід: ${formatTokens(model.outputTokenLimit)}",
                    style = TabularTimestampStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun formatTokens(count: Int): String {
    return when {
        count >= 1_000_000 -> "${count / 1_000_000}M"
        count >= 1_000 -> "${count / 1_000}K"
        else -> "$count"
    }
}
