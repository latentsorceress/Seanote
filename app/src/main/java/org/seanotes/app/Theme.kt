package org.seanotes.app

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Seafile's amber/orange as a Material colour scheme (used when "Material You colours" is off). */
private val BrandLight = lightColorScheme(
    primary = Color(0xFF9A5B00), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDB0), onPrimaryContainer = Color(0xFF311A00),
    secondary = Color(0xFF6F5B40), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFADEBC), onSecondaryContainer = Color(0xFF271905),
    background = Color(0xFFFFF8F3), onBackground = Color(0xFF211A12),
    surface = Color(0xFFFFF8F3), onSurface = Color(0xFF211A12),
    surfaceVariant = Color(0xFFF0E0CF), onSurfaceVariant = Color(0xFF4F4538),
    outline = Color(0xFF827568), outlineVariant = Color(0xFFD4C4B4),
)
private val BrandDark = darkColorScheme(
    primary = Color(0xFFFFB84D), onPrimary = Color(0xFF4A2800),
    primaryContainer = Color(0xFF6B3D00), onPrimaryContainer = Color(0xFFFFDDB0),
    secondary = Color(0xFFDEC1A0), onSecondary = Color(0xFF3E2D16),
    secondaryContainer = Color(0xFF574329), onSecondaryContainer = Color(0xFFFADEBC),
    background = Color(0xFF18120B), onBackground = Color(0xFFEEE0D4),
    surface = Color(0xFF18120B), onSurface = Color(0xFFEEE0D4),
    surfaceVariant = Color(0xFF4F4538), onSurfaceVariant = Color(0xFFD4C4B4),
    outline = Color(0xFF9E8E7E), outlineVariant = Color(0xFF4F4538),
)

/** Same colours, but with true-black surfaces (kept slightly lifted for cards so they stay visible on OLED). */
private fun ColorScheme.pureBlack() = copy(
    background = Color.Black, surface = Color.Black, surfaceDim = Color.Black,
    surfaceBright = Color(0xFF1E1E1E),
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0A0A0A),
    surfaceContainer = Color(0xFF111111), surfaceContainerHigh = Color(0xFF181818), surfaceContainerHighest = Color(0xFF1F1F1F),
    surfaceVariant = Color(0xFF1F1F1F),
)

/** mode: "system" | "light" | "dark" */
@Composable
fun resolveDark(mode: String): Boolean = when (mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }

@Composable
fun SeaNotesTheme(dark: Boolean, pureBlack: Boolean, dynamic: Boolean, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val base = when {
        dynamic && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> BrandDark
        else -> BrandLight
    }
    MaterialTheme(colorScheme = if (dark && pureBlack) base.pureBlack() else base, content = content)
}
