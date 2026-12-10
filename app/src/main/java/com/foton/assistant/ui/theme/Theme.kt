package com.foton.assistant.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val FotonBlue = Color(0xFF3D86F0)
val FotonGreen = Color(0xFF35C761)
val FotonRed = Color(0xFFE0564F)
val FotonMuted = Color(0xFF8A93B8)

private val scheme = darkColorScheme(
    primary = FotonBlue,
    onPrimary = Color.White,
    secondary = FotonGreen,
    onSecondary = Color(0xFF04150A),
    background = Color(0xFF0B0F1E),
    onBackground = Color(0xFFE6E9F5),
    surface = Color(0xFF131A33),
    onSurface = Color(0xFFE6E9F5),
    surfaceVariant = Color(0xFF1B2444),
    onSurfaceVariant = Color(0xFFB4BCD9),
    surfaceContainer = Color(0xFF131A33),
    surfaceContainerHigh = Color(0xFF1B2444),
    error = FotonRed,
)

@Composable
fun FotonTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
