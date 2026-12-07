package dev.nikonsnap.ui.theme

import android.app.Activity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

@Immutable
data class NikonsnapPalette(
    val canvasTop: Color,
    val canvasMid: Color,
    val canvasBottom: Color,
    val glassFillTop: Color,
    val glassFillBottom: Color,
    val glassStrongFill: Color,
    val glassBorderTop: Color,
    val glassBorderBottom: Color,
    val glassHighlight: Color,
    val sheetSurface: Color,
    val dockSurface: Color,
    val hairline: Color,
    val ink: Color,
    val inkSecondary: Color,
    val inkTertiary: Color,
    val primaryFill: Color,
    val onPrimaryFill: Color,
    val accentStart: Color,
    val accentEnd: Color,
    val goldStart: Color,
    val goldEnd: Color,
    val onGold: Color,
    val sky: Color,
    val liveRed: Color,
    val success: Color,
    val danger: Color,
    val thumbPlaceholder: Color,
)

private val DarkPalette = NikonsnapPalette(
    canvasTop = Color(0xFF0D1017),
    canvasMid = Color(0xFF090A0F),
    canvasBottom = Color(0xFF06070A),
    glassFillTop = Color(0xD9161820),
    glassFillBottom = Color(0xC2101218),
    glassStrongFill = Color(0xEB212430),
    glassBorderTop = Color(0x2BFFFFFF),
    glassBorderBottom = Color(0x0CFFFFFF),
    glassHighlight = Color(0x42FFFFFF),
    sheetSurface = Color(0xF714161E),
    dockSurface = Color(0xEB12141B),
    hairline = Color(0x18FFFFFF),
    ink = Color(0xFFF5F6F8),
    inkSecondary = Color(0xFF9AA1B2),
    inkTertiary = Color(0xFF636A7B),
    primaryFill = Color(0xFFF4F5F7),
    onPrimaryFill = Color(0xFF0B0C10),
    accentStart = Color(0xFF7A99C2),
    accentEnd = Color(0xFF9AB4D8),
    goldStart = Color(0xFFE6BE4E),
    goldEnd = Color(0xFFC99D2E),
    onGold = Color(0xFF14110A),
    sky = Color(0xFF8FB4E6),
    liveRed = Color(0xFFE55366),
    success = Color(0xFF34C77B),
    danger = Color(0xFFE55366),
    thumbPlaceholder = Color(0xFF151821),
)

val LocalNikonsnapPalette = staticCompositionLocalOf { DarkPalette }

val NikonsnapColors: NikonsnapPalette
    @Composable get() = LocalNikonsnapPalette.current

private val DarkMaterialColors = darkColorScheme(
    primary = DarkPalette.primaryFill,
    onPrimary = DarkPalette.onPrimaryFill,
    primaryContainer = DarkPalette.glassStrongFill,
    onPrimaryContainer = DarkPalette.ink,
    secondary = DarkPalette.goldStart,
    onSecondary = DarkPalette.onGold,
    background = DarkPalette.canvasMid,
    onBackground = DarkPalette.ink,
    surface = DarkPalette.sheetSurface,
    onSurface = DarkPalette.ink,
    surfaceVariant = DarkPalette.glassFillTop,
    onSurfaceVariant = DarkPalette.inkSecondary,
    outline = DarkPalette.hairline,
    error = DarkPalette.danger,
)

private val NikonsnapShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
)

@Composable
fun NikonsnapTheme(
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
    }

    CompositionLocalProvider(LocalNikonsnapPalette provides DarkPalette) {
        MaterialTheme(
            colorScheme = DarkMaterialColors,
            typography = MaterialTypography,
            shapes = NikonsnapShapes,
            content = content,
        )
    }
}
