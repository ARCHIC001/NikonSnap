package dev.nikonsnap.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFFD28A00),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDB4),
    onPrimaryContainer = Color(0xFF2D1700),
    secondary = Color(0xFF6B5D3F),
    background = Color(0xFFFFF8F1),
    surface = Color(0xFFFFF8F1),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB74D),
    onPrimary = Color(0xFF4A2C00),
    primaryContainer = Color(0xFF6B4300),
    onPrimaryContainer = Color(0xFFFFDDB4),
    secondary = Color(0xFFE0C38A),
    background = Color(0xFF141414),
    surface = Color(0xFF1A1A1A),
    surfaceVariant = Color(0xFF242424),
    onSurfaceVariant = Color(0xFFC9C2B5),
)

@Composable
fun NikonsnapTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
