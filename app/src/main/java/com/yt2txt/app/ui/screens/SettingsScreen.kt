package com.yt2txt.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalContext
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
import com.yt2txt.app.ui.theme.FoldableLayoutMode
import com.yt2txt.app.ui.theme.TabularTimestampStyle
import com.yt2txt.app.ui.theme.ThemePreference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: GeminiSettingsUiState,
    ytDlpState: YtDlpUiState,
    layoutMode: FoldableLayoutMode,
    themePreference: ThemePreference,
    onBack: () -> Unit,
    onLayoutModeChange: (FoldableLayoutMode) -> Unit,
    onThemeChange: (ThemePreference) -> Unit,
    onYtDlpChannelChange: (YtDlpUpdateChannel) -> Unit,
    onUpdateYtDlp: () -> Unit,
    onKeyInputChange: (String) -> Unit,
    onVerifyAndRefresh: (useEnteredKey: Boolean) -> Unit,
    onDeleteKey: () -> Unit,
    onModelSearchChange: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onDataConsentChange: (Boolean) -> Unit,
    onFreeTierConfirmedChange: (Boolean) -> Unit
) {
    var showKeyPlain by rememberSaveable { mutableStateOf(false) }
    var replacingKey by rememberSaveable { mutableStateOf(false) }

    val context = LocalContext.current
    val appVersionLabel = remember(context) {
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            "v${info.versionName ?: "1.0.0"} (збірка $code)"
        } catch (_: Exception) {
            "v1.0.0"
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
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // App version header
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "YT2TXT",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "Версія $appVersionLabel",
                            style = TabularTimestampStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Pixel Fold 2023 & Theme section
            item {
                Text(
                    text = "Екран Pixel Fold та тема",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = layoutMode == FoldableLayoutMode.AUTO,
                        onClick = { onLayoutModeChange(FoldableLayoutMode.AUTO) },
                        label = { Text("Авто (Fold)", maxLines = 1, softWrap = false) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = layoutMode == FoldableLayoutMode.COMPACT_SINGLE,
                        onClick = { onLayoutModeChange(FoldableLayoutMode.COMPACT_SINGLE) },
                        label = { Text("Складений", maxLines = 1, softWrap = false) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = layoutMode == FoldableLayoutMode.FOLD_DUAL_PANE,
                        onClick = { onLayoutModeChange(FoldableLayoutMode.FOLD_DUAL_PANE) },
                        label = { Text("Розкладений", maxLines = 1, softWrap = false) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = themePreference == ThemePreference.SYSTEM,
                        onClick = { onThemeChange(ThemePreference.SYSTEM) },
                        label = { Text("Системна", maxLines = 1, softWrap = false) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = themePreference == ThemePreference.LIGHT,
                        onClick = { onThemeChange(ThemePreference.LIGHT) },
                        label = { Text("Світла", maxLines = 1, softWrap = false) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = themePreference == ThemePreference.DARK,
                        onClick = { onThemeChange(ThemePreference.DARK) },
                        label = { Text("Темна", maxLines = 1, softWrap = false) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            item { HorizontalDivider() }

            // Embedded yt-dlp section
            item {
                Text(
                    text = "Завантажувач YouTube (yt-dlp)",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(Modifier.height(6.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = when {
                                ytDlpState.isLoadingVersion -> "Версія yt-dlp: перевірка…"
                                !ytDlpState.version.isNullOrBlank() -> "Встановлена версія yt-dlp: ${ytDlpState.version}"
                                else -> "Вбудований yt-dlp готовий до роботи"
                            },
                            style = TabularTimestampStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "yt-dlp вбудовано в застосунок (без Termux). Якщо YouTube змінив формат сторінок, оновіть yt-dlp без перезбірки APK.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = ytDlpState.channel == YtDlpUpdateChannel.STABLE,
                                onClick = { onYtDlpChannelChange(YtDlpUpdateChannel.STABLE) },
                                enabled = !ytDlpState.isUpdating,
                                label = { Text("Stable", maxLines = 1, softWrap = false) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                            FilterChip(
                                selected = ytDlpState.channel == YtDlpUpdateChannel.NIGHTLY,
                                onClick = { onYtDlpChannelChange(YtDlpUpdateChannel.NIGHTLY) },
                                enabled = !ytDlpState.isUpdating,
                                label = { Text("Nightly", maxLines = 1, softWrap = false) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                        Button(
                            onClick = onUpdateYtDlp,
                            enabled = !ytDlpState.isUpdating,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            if (ytDlpState.isUpdating) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.height(20.dp).width(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Оновлення yt-dlp…")
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Оновити yt-dlp")
                            }
                        }
                        ytDlpState.statusMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        ytDlpState.errorMessage?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            item { HorizontalDivider() }

            // Gemini Free Tier section
            item {
                Text(
                    text = "Gemini API (Free Tier)",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(Modifier.height(6.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Перевірте тариф проєкту (Free) у Google AI Studio → Projects (aistudio.google.com/projects). Передається лише текст сегментів; на Free Tier Google може використовувати його для покращення сервісів.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Тарифи перевірено: ${state.catalogVerifiedAt} (до ${state.catalogValidUntil})",
                            style = TabularTimestampStyle,
                            color = if (state.catalogIsStale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onDataConsentChange(!state.dataConsentAccepted) }
                        ) {
                            Checkbox(
                                checked = state.dataConsentAccepted,
                                onCheckedChange = onDataConsentChange
                            )
                            Spacer(Modifier.width(4.dp))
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
                            Checkbox(
                                checked = state.freeTierConfirmedInSession,
                                onCheckedChange = onFreeTierConfirmedChange
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Підтверджую Free Tier проєкту ключа (діє для всіх сеансів)",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            // API key management
            item {
                if (state.hasKey && !replacingKey) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "API-ключ збережено (зашифровано Android Keystore)",
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            Button(
                                onClick = { onVerifyAndRefresh(false) },
                                enabled = !state.isLoading,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Оновити моделі", maxLines = 1, softWrap = false)
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = { replacingKey = true },
                                    enabled = !state.isLoading,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Замінити ключ", maxLines = 1, softWrap = false)
                                }
                                OutlinedButton(
                                    onClick = {
                                        replacingKey = false
                                        onDeleteKey()
                                    },
                                    enabled = !state.isLoading,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Видалити ключ", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                        Button(
                            onClick = {
                                onVerifyAndRefresh(true)
                                replacingKey = false
                            },
                            enabled = !state.isLoading && state.keyInput.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                        ) {
                            Text(
                                text = "Перевірити ключ та оновити моделі",
                                textAlign = TextAlign.Center
                            )
                        }
                        if (replacingKey) {
                            OutlinedButton(
                                onClick = { replacingKey = false },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                            ) {
                                Text("Скасувати", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }

            if (state.isLoading) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text("Завантаження реального каталогу моделей з Gemini API…")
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
                        Text(err, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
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
                        Text(info, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            // Models search & status header
            item {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Доступні моделі Free Tier (${filteredModels.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (state.updatedAtMs != null) {
                        val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
                        val tag = if (state.isFromCache) "Кеш • " else "Оновлено • "
                        Text(
                            text = "$tag${fmt.format(Date(state.updatedAtMs))}",
                            style = TabularTimestampStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = onModelSearchChange,
                    placeholder = { Text("Пошук моделі за назвою або ID…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (filteredModels.isEmpty() && !state.isLoading) {
                item {
                    Text(
                        text = if (state.hasKey) {
                            "Список моделей порожній. Натисніть «Оновити моделі», щоб завантажити каталог з Gemini API."
                        } else {
                            "Введіть свій API-ключ Gemini і натисніть «Перевірити ключ та оновити моделі». Застосунок ніколи не вигадує назви моделей."
                        },
                        style = MaterialTheme.typography.bodyMedium,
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
                            .heightIn(min = 52.dp)
                    ) {
                        Text("Повернутися до документа")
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
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = selected, onClick = onSelect)
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = model.displayName, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = model.name,
                    style = TabularTimestampStyle,
                    color = MaterialTheme.colorScheme.primary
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
        count >= 1_000_000 -> "${count / 1_000_000}M токенів"
        count >= 1_000 -> "${count / 1_000}K токенів"
        else -> "$count токенів"
    }
}
