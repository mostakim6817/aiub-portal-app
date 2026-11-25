package com.alphax.aiubportal.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

private val DarkPalette = darkColorScheme(
    primary = BrandSkyBlue,
    onPrimary = CanvasDark,
    primaryContainer = BrandPrimaryBlue,
    onPrimaryContainer = Color.White,
    secondary = BrandAccentBlue,
    onSecondary = Color.White,
    background = CanvasDark,
    onBackground = InkDark,
    surface = CardDark,
    onSurface = InkDark,
    surfaceVariant = CardMutedDark,
    onSurfaceVariant = InkSubtleDark,
    outline = BorderDark,
    outlineVariant = BorderDark,
    error = StatusDanger,
    onError = Color.White
)

private val LightPalette = lightColorScheme(
    primary = BrandPrimaryBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3EDFA),
    onPrimaryContainer = BrandPrimaryBlue,
    secondary = BrandAccentBlue,
    onSecondary = Color.White,
    background = CanvasLight,
    onBackground = InkLight,
    surface = CardLight,
    onSurface = InkLight,
    surfaceVariant = CardMutedLight,
    onSurfaceVariant = InkSubtleLight,
    outline = BorderLight,
    outlineVariant = BorderLight,
    error = StatusDanger,
    onError = Color.White
)

val LocalMotionEnabled = staticCompositionLocalOf { true }

@Composable
fun PortalTheme(
    themeMode: String = "dark",
    motionEnabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    CompositionLocalProvider(LocalMotionEnabled provides motionEnabled) {
        MaterialTheme(
            colorScheme = if (useDark) DarkPalette else LightPalette,
            typography = BrandTypography,
            content = content
        )
    }
}
