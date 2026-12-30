package com.yt2txt.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Editorial Studio / Paper & Ink palette — crisp legibility for long transcripts
private val LightColors = lightColorScheme(
    primary = Color(0xFF1B4965),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E8F5),
    onPrimaryContainer = Color(0xFF0A2436),
    secondary = Color(0xFF9A6324),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF7E4C6),
    onSecondaryContainer = Color(0xFF331E06),
    tertiary = Color(0xFF2D6A4F),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD3EFE0),
    onTertiaryContainer = Color(0xFF0B291B),
    background = Color(0xFFF8F6F1),
    onBackground = Color(0xFF1A1C1E),
    surface = Color(0xFFFDFBF7),
    onSurface = Color(0xFF1A1C1E),
    surfaceVariant = Color(0xFFECE8DF),
    onSurfaceVariant = Color(0xFF474A4F),
    outline = Color(0xFF787B80),
    outlineVariant = Color(0xFFD4CFC4),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8CC5E8),
    onPrimary = Color(0xFF062C42),
    primaryContainer = Color(0xFF143C54),
    onPrimaryContainer = Color(0xFFD6E8F5),
    secondary = Color(0xFFE9B44C),
    onSecondary = Color(0xFF2B1902),
    secondaryContainer = Color(0xFF51340B),
    onSecondaryContainer = Color(0xFFF7E4C6),
    tertiary = Color(0xFF7ED4A8),
    onTertiary = Color(0xFF052E1D),
    tertiaryContainer = Color(0xFF1B4B36),
    onTertiaryContainer = Color(0xFFD3EFE0),
    background = Color(0xFF111418),
    onBackground = Color(0xFFE8E6E1),
    surface = Color(0xFF171B20),
    onSurface = Color(0xFFE8E6E1),
    surfaceVariant = Color(0xFF232830),
    onSurfaceVariant = Color(0xFFB9BDC4),
    outline = Color(0xFF8B9098),
    outlineVariant = Color(0xFF343B46),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC)
)

val TabularTimestampStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontFeatureSettings = "tnum",
    fontWeight = FontWeight.Medium,
    fontSize = 12.sp,
    lineHeight = 16.sp
)

val TabularTimerStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontFeatureSettings = "tnum",
    fontWeight = FontWeight.SemiBold,
    fontSize = 36.sp,
    lineHeight = 42.sp
)

private val Yt2TxtTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 28.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 26.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 22.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    )
)

enum class ThemePreference {
    SYSTEM, LIGHT, DARK
}

enum class FoldableLayoutMode {
    AUTO,           // Pixel Fold adaptive: compact when folded, list-detail when unfolded
    COMPACT_SINGLE, // Force single-pane (folded phone mode)
    FOLD_DUAL_PANE  // Force two-pane list-detail (Pixel Fold 2023 unfolded mode)
}

@Composable
fun Yt2TxtTheme(
    themePreference: ThemePreference = ThemePreference.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themePreference) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = Yt2TxtTypography,
        content = content
    )
}
