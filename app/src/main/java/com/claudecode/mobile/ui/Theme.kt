package com.claudecode.mobile.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Bg = Color(0xFF1F1E1D)
val SurfaceColor = Color(0xFF2A2826)
val SurfaceHigh = Color(0xFF383430)
val CodeBg = Color(0xFF171614)
val Primary = Color(0xFFD97757)
val OnPrimary = Color(0xFF1F1512)
val OnBg = Color(0xFFF3EEE6)
val OnSurfaceVariant = Color(0xFFB9B0A5)
val Outline = Color(0xFF5A534B)
val ErrorColor = Color(0xFFE5484D)

private val Scheme = darkColorScheme(
    primary = Primary,
    onPrimary = OnPrimary,
    background = Bg,
    onBackground = OnBg,
    surface = SurfaceColor,
    onSurface = OnBg,
    surfaceVariant = SurfaceHigh,
    onSurfaceVariant = OnSurfaceVariant,
    outline = Outline,
    error = ErrorColor,
    onError = Color.White,
    primaryContainer = Primary,
    onPrimaryContainer = OnPrimary
)

@Composable
fun ClaudeCodeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, content = content)
}
