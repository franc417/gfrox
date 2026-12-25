package com.gfrox.mpesa

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// Black and white, like the icon. Colour appears only where it means something.
private val LightColors = lightColorScheme(
    primary = Color.Black, onPrimary = Color.White,
    primaryContainer = Color(0xFFEDEDEF), onPrimaryContainer = Color.Black,
    secondary = Color(0xFF3A3A3C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEDEDEF), onSecondaryContainer = Color.Black,
    background = Color.White, onBackground = Color.Black,
    surface = Color.White, onSurface = Color.Black,
    surfaceVariant = Color(0xFFF2F2F3), onSurfaceVariant = Color(0xFF6C6C70),
    surfaceTint = Color.Black, outline = Color(0xFFC7C7CC), outlineVariant = Color(0xFFE5E5E7),
    error = Color(0xFFC62828),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color(0xFFF7F7F8),
    surfaceContainerHigh = Color(0xFFF7F7F8), surfaceContainerHighest = Color(0xFFEDEDEF)
)

private val DarkColors = darkColorScheme(
    primary = Color.White, onPrimary = Color.Black,
    primaryContainer = Color(0xFF2C2C2E), onPrimaryContainer = Color.White,
    secondary = Color(0xFFD1D1D6), onSecondary = Color.Black,
    secondaryContainer = Color(0xFF2C2C2E), onSecondaryContainer = Color.White,
    background = Color.Black, onBackground = Color.White,
    surface = Color.Black, onSurface = Color.White,
    surfaceVariant = Color(0xFF1C1C1E), onSurfaceVariant = Color(0xFF98989F),
    surfaceTint = Color.White, outline = Color(0xFF48484A), outlineVariant = Color(0xFF232325),
    error = Color(0xFFFF6B6B),
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF141416), surfaceContainer = Color(0xFF161618),
    surfaceContainerHigh = Color(0xFF1C1C1E), surfaceContainerHighest = Color(0xFF2C2C2E)
)

data class Signals(val good: Color, val warn: Color, val bad: Color)

val LightSignals = Signals(Color(0xFF0F7B45), Color(0xFF9A5B00), Color(0xFFC62828))
val DarkSignals = Signals(Color(0xFF3DDC84), Color(0xFFFFB547), Color(0xFFFF6B6B))
val LocalSignals = staticCompositionLocalOf { LightSignals }

@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSignals provides if (dark) DarkSignals else LightSignals) {
        MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)
    }
}

/** A torn receipt: rounded top and a zig-zag bottom edge, the same shape as the app icon. */
object ReceiptShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = with(density) { 20.dp.toPx() }
        val tooth = with(density) { 7.dp.toPx() }
        val count = (size.width / (tooth * 2.2f)).toInt().coerceAtLeast(1)
        val w = size.width / count
        val path = Path().apply {
            moveTo(0f, r)
            quadraticBezierTo(0f, 0f, r, 0f)
            lineTo(size.width - r, 0f)
            quadraticBezierTo(size.width, 0f, size.width, r)
            lineTo(size.width, size.height - tooth)
            for (i in count downTo 1) {
                lineTo(w * i - w / 2, size.height)
                lineTo(w * (i - 1), size.height - tooth)
            }
            close()
        }
        return Outline.Generic(path)
    }
}
