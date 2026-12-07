package com.toxon.dashboard.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object DashboardPalette {
    val Canvas = Color(0xFF05080F)
    val CardSurface = Color(0xFF101827)
    val CardElevated = Color(0xFF1A2538)
    val CardBorder = Color(0xFF27354D)
    val PrimaryCyan = Color(0xFF38BDF8)
    val NavGreen = Color(0xFF22C55E)
    val AlertAmber = Color(0xFFF59E0B)
    val DangerRed = Color(0xFFEF4444)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
}

private val DashboardColorScheme = darkColorScheme(
    primary = DashboardPalette.PrimaryCyan,
    onPrimary = Color(0xFF03141E),
    secondary = DashboardPalette.NavGreen,
    onSecondary = Color(0xFF041A0D),
    tertiary = DashboardPalette.AlertAmber,
    background = DashboardPalette.Canvas,
    onBackground = DashboardPalette.TextPrimary,
    surface = DashboardPalette.CardSurface,
    onSurface = DashboardPalette.TextPrimary,
    surfaceVariant = DashboardPalette.CardElevated,
    onSurfaceVariant = DashboardPalette.TextSecondary,
    outline = DashboardPalette.CardBorder,
    error = DashboardPalette.DangerRed,
)

@Composable
fun ToxonDashboardTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DashboardColorScheme,
        content = content,
    )
}
