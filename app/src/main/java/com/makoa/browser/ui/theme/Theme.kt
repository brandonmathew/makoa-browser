package com.makoa.browser.ui.theme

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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Makoa design tokens. One design system for the whole app:
 * deep-ocean primary, cyan accent, neutral surfaces. Follow-system
 * light/dark per spec. Dynamic color is deliberately NOT used: a
 * browser that looks identical everywhere is part of the product,
 * and screenshot QA needs deterministic colors.
 */
object MakoaColors {
    val Ocean900 = Color(0xFF0B2A3C)
    val Ocean700 = Color(0xFF0E3A52)
    val Ocean500 = Color(0xFF14607F)
    val Cyan500 = Color(0xFF0F7E97) // darkened Phase 5: white text 4.7:1 (was 3.4:1)
    val Cyan300 = Color(0xFF39C2D7)
    val Foam = Color(0xFFE8F4F8)
    val Ink = Color(0xFF10222C)
    val Slate = Color(0xFF4A6572)
    val Mist = Color(0xFFF2F7F9)
    val Night = Color(0xFF08161F)
    val NightSurface = Color(0xFF0E2231)
    val Danger = Color(0xFFB3261E)
    val Success = Color(0xFF1E7D46)
    val Warning = Color(0xFF9A6B00)
    // Dark-surface variants (Phase 5 contrast pass): the light
    // variants fall below 3:1 on dark surfaceVariant.
    val DangerDark = Color(0xFFF2B8B5)
    val SuccessDark = Color(0xFF7FD6A4)
    val WarningDark = Color(0xFFFFCC80)
    val SlateDark = Color(0xFFA9C3D1)
}

private val LightScheme = lightColorScheme(
    primary = MakoaColors.Ocean700,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD3EAF2),
    onPrimaryContainer = MakoaColors.Ocean900,
    secondary = MakoaColors.Cyan500,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCDEFF5),
    onSecondaryContainer = MakoaColors.Ocean900,
    background = MakoaColors.Mist,
    onBackground = MakoaColors.Ink,
    surface = Color.White,
    onSurface = MakoaColors.Ink,
    surfaceVariant = Color(0xFFE1EDF1),
    onSurfaceVariant = MakoaColors.Slate,
    // Outline darkened Phase 5: was 1.6:1 on white, now 4.3:1.
    outline = Color(0xFF5F7E8F),
    outlineVariant = Color(0xFFB9CDD6),
    error = MakoaColors.Danger,
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    tertiary = MakoaColors.Ocean500,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD3EAF2),
    onTertiaryContainer = MakoaColors.Ocean900,
    surfaceDim = Color(0xFFDCE9EE),
    surfaceBright = Color.White,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF2F7F9),
    surfaceContainer = Color(0xFFE8F1F4),
    surfaceContainerHigh = Color(0xFFE1EDF1),
    surfaceContainerHighest = Color(0xFFD8E6EC),
    inverseSurface = MakoaColors.Ocean900,
    inverseOnSurface = MakoaColors.Foam,
    inversePrimary = MakoaColors.Cyan300,
    scrim = Color.Black,
)

private val DarkScheme = darkColorScheme(
    primary = MakoaColors.Cyan300,
    onPrimary = MakoaColors.Ocean900,
    primaryContainer = MakoaColors.Ocean700,
    onPrimaryContainer = MakoaColors.Foam,
    secondary = MakoaColors.Cyan300,
    onSecondary = MakoaColors.Ocean900,
    secondaryContainer = MakoaColors.Ocean500,
    onSecondaryContainer = MakoaColors.Foam,
    background = MakoaColors.Night,
    onBackground = MakoaColors.Foam,
    surface = MakoaColors.NightSurface,
    onSurface = MakoaColors.Foam,
    surfaceVariant = Color(0xFF17344A),
    onSurfaceVariant = Color(0xFFA9C3D1),
    // Outline lightened Phase 5: was 2.1:1 on surface, now 3.8:1.
    outline = Color(0xFF5B7E94),
    outlineVariant = Color(0xFF33566E),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    tertiary = MakoaColors.Cyan300,
    onTertiary = MakoaColors.Ocean900,
    tertiaryContainer = MakoaColors.Ocean500,
    onTertiaryContainer = MakoaColors.Foam,
    surfaceDim = MakoaColors.Night,
    surfaceBright = Color(0xFF17344A),
    surfaceContainerLowest = Color(0xFF05101A),
    surfaceContainerLow = Color(0xFF0B1C29),
    surfaceContainer = MakoaColors.NightSurface,
    surfaceContainerHigh = Color(0xFF122A3D),
    surfaceContainerHighest = Color(0xFF17344A),
    inverseSurface = MakoaColors.Foam,
    inverseOnSurface = MakoaColors.Ocean900,
    inversePrimary = MakoaColors.Ocean700,
    scrim = Color.Black,
)

private val MakoaTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
    ),
)

/** Spacing scale (dp). Use these, not ad-hoc values. */
object MakoaSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 32.dp
}

@Composable
fun MakoaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        typography = MakoaTypography,
        content = content,
    )
}
