package com.iamfaizankhalid.mithaq.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Mithaq's palette comes from the emerald-and-gold seal: deep emerald for
 * structure, muted gold for accents, and a warm paper tone for surfaces.
 */
private val LightColors = lightColorScheme(
    primary = Color(0xFF0F4D3A),
    onPrimary = Color(0xFFFBF8F1),
    primaryContainer = Color(0xFFDCE9E0),
    onPrimaryContainer = Color(0xFF062A1F),
    secondary = Color(0xFF8B6A2E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF3E7C9),
    onSecondaryContainer = Color(0xFF33260A),
    tertiary = Color(0xFF4E6359),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD9E5DC),
    onTertiaryContainer = Color(0xFF0C1F18),
    background = Color(0xFFF7F3EA),
    onBackground = Color(0xFF17201C),
    surface = Color(0xFFF7F3EA),
    onSurface = Color(0xFF17201C),
    surfaceVariant = Color(0xFFE8E2D6),
    onSurfaceVariant = Color(0xFF5A655F),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFCF9F2),
    surfaceContainer = Color(0xFFF2EDE2),
    surfaceContainerHigh = Color(0xFFEAE4D7),
    surfaceContainerHighest = Color(0xFFE1DACB),
    outline = Color(0xFF7C8781),
    outlineVariant = Color(0xFFD8D1C3),
    error = Color(0xFFA23B32),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF8DDD8),
    onErrorContainer = Color(0xFF3F0A06),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA8D2BD),
    onPrimary = Color(0xFF0A2A1E),
    primaryContainer = Color(0xFF0F3A2C),
    onPrimaryContainer = Color(0xFFC9E6D6),
    secondary = Color(0xFFD9BE85),
    onSecondary = Color(0xFF2B210B),
    secondaryContainer = Color(0xFF3A2E14),
    onSecondaryContainer = Color(0xFFF2E1BB),
    tertiary = Color(0xFFB7C9BE),
    onTertiary = Color(0xFF0A1F16),
    tertiaryContainer = Color(0xFF21382D),
    onTertiaryContainer = Color(0xFFD3E5DA),
    background = Color(0xFF07130E),
    onBackground = Color(0xFFE2E8E3),
    surface = Color(0xFF07130E),
    onSurface = Color(0xFFE2E8E3),
    surfaceVariant = Color(0xFF26342D),
    onSurfaceVariant = Color(0xFFB8C5BD),
    surfaceContainerLowest = Color(0xFF040C09),
    surfaceContainerLow = Color(0xFF0C1A14),
    surfaceContainer = Color(0xFF10211A),
    surfaceContainerHigh = Color(0xFF182B22),
    surfaceContainerHighest = Color(0xFF20372C),
    outline = Color(0xFF84938A),
    outlineVariant = Color(0xFF2E4037),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

/** A quiet serif for names and headings; a clean sans for everything else. */
private val AppTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 48.sp,
        lineHeight = 54.sp,
        letterSpacing = (-0.5).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 40.sp,
        lineHeight = 46.sp,
        letterSpacing = (-0.4).sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 34.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 32.sp,
        lineHeight = 38.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 28.sp,
        lineHeight = 34.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 24.sp,
        lineHeight = 30.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 21.sp,
        lineHeight = 27.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.2.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.25.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.9.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.7.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.6.sp,
    ),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun MithaqTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        shapes = AppShapes,
        typography = AppTypography,
        content = content,
    )
}
