package com.yt2txt.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yt2txt.app.data.db.DocumentStatus

data class StatusStyle(
    val label: String,
    val containerColor: Color,
    val contentColor: Color,
    val icon: ImageVector
)

@Composable
fun statusStyleFor(statusName: String): StatusStyle {
    val cs = MaterialTheme.colorScheme
    return when (runCatching { DocumentStatus.valueOf(statusName) }.getOrNull()) {
        DocumentStatus.RECORDED -> StatusStyle("Збережено", cs.secondaryContainer, cs.onSecondaryContainer, Icons.Default.CheckCircle)
        DocumentStatus.READY -> StatusStyle("Готово", cs.tertiaryContainer, cs.onTertiaryContainer, Icons.Default.CheckCircle)
        DocumentStatus.DOWNLOADING -> StatusStyle("Завантаження", cs.primaryContainer, cs.onPrimaryContainer, Icons.Default.HourglassTop)
        DocumentStatus.DECODING, DocumentStatus.PREPARING -> StatusStyle("Підготовка", cs.primaryContainer, cs.onPrimaryContainer, Icons.Default.HourglassTop)
        DocumentStatus.DETECTING_LANGUAGE -> StatusStyle("Мова…", cs.primaryContainer, cs.onPrimaryContainer, Icons.Default.Language)
        DocumentStatus.TRANSCRIBING -> StatusStyle("Розпізнавання", cs.primaryContainer, cs.onPrimaryContainer, Icons.Default.HourglassTop)
        DocumentStatus.TRANSLATING -> StatusStyle("Переклад", cs.secondaryContainer, cs.onSecondaryContainer, Icons.Default.HourglassTop)
        DocumentStatus.NEEDS_MANUAL_LANGUAGE -> StatusStyle("Оберіть мову", cs.secondaryContainer, cs.onSecondaryContainer, Icons.Default.Language)
        DocumentStatus.CANCELLED -> StatusStyle("Скасовано", cs.surfaceVariant, cs.onSurfaceVariant, Icons.Default.PauseCircleOutline)
        DocumentStatus.FAILED, null -> StatusStyle("Помилка", cs.errorContainer, cs.onErrorContainer, Icons.Default.ErrorOutline)
    }
}

@Composable
fun StatusBadge(statusName: String, modifier: Modifier = Modifier) {
    val style = statusStyleFor(statusName)
    Surface(
        color = style.containerColor,
        contentColor = style.contentColor,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.semantics { contentDescription = "Стан запису: ${style.label}" }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Icon(
                imageVector = style.icon,
                contentDescription = null,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = style.label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

fun languageDisplayLabel(code: String?): String = when (code?.lowercase()) {
    "auto" -> "Авто"
    "uk" -> "Українська"
    "en" -> "Англійська"
    "ru" -> "Російська"
    null, "" -> "—"
    else -> code.uppercase()
}

/**
 * Shared single-row segmented control used consistently across the whole app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> CompactSegmentedOptionRow(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        options.forEachIndexed { idx, (value, label) ->
            SegmentedButton(
                selected = selected == value,
                onClick = { onSelect(value) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index = idx, count = options.size),
                label = {
                    Text(
                        text = label,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    }
}

/**
 * Unified compact single-row language selector (`Авто | Укр | Eng | Рус`).
 * Zero wrapping and zero off-screen clipping on both folded and unfolded Pixel Fold.
 */
@Composable
fun LanguageSelectorRow(
    selectedLanguage: String,
    onSelect: (String) -> Unit,
    includeAuto: Boolean = true,
    modifier: Modifier = Modifier
) {
    val options = buildList {
        if (includeAuto) add("auto" to "Авто")
        add("uk" to "Укр")
        add("en" to "Eng")
        add("ru" to "Рус")
    }
    CompactSegmentedOptionRow(
        options = options,
        selected = selectedLanguage.lowercase(),
        onSelect = onSelect,
        modifier = modifier
    )
}

@Composable
fun LiveLevelMeter(
    history: List<Float>,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    val barColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .background(trackColor, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics {
                contentDescription = if (active) "Індикатор рівня мікрофона активний" else "Індикатор рівня на паузі"
            }
    ) {
        val bars = 36
        val spacing = 4.dp.toPx()
        val barWidth = ((size.width - spacing * (bars - 1)) / bars).coerceAtLeast(2f)
        val centerY = size.height / 2f
        val padded = if (history.size >= bars) history.takeLast(bars) else List(bars - history.size) { 0f } + history

        padded.forEachIndexed { i, amp ->
            val h = (size.height * (0.12f + amp.coerceIn(0f, 1f) * 0.88f)).coerceAtLeast(4f)
            val x = i * (barWidth + spacing)
            drawRoundRect(
                color = barColor.copy(alpha = if (active) 0.4f + 0.6f * amp.coerceIn(0f, 1f) else 0.4f),
                topLeft = Offset(x, centerY - h / 2f),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}
