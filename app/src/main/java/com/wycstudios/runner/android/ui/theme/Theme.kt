package com.wycstudios.runner.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val RunnerCanvas = Color(0xFF0C0D10)
val RunnerSurface = Color(0xFF14161B)
val RunnerForeground = Color(0xFFDCDCE0)
val RunnerSecondary = Color(0xFF8E929E)
val RunnerAccent = Color(0xFF34D399)
val RunnerWarning = Color(0xFFF59E0B)

private val RunnerDarkColorScheme = darkColorScheme(
    primary = RunnerAccent,
    onPrimary = RunnerCanvas,
    secondary = RunnerSecondary,
    background = RunnerCanvas,
    onBackground = RunnerForeground,
    surface = RunnerSurface,
    onSurface = RunnerForeground,
    surfaceVariant = Color(0xFF1C1F26),
    onSurfaceVariant = RunnerSecondary,
)

@Composable
fun RunnerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RunnerDarkColorScheme,
        content = content,
    )
}
