package com.cezar.camera

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cezar.camera.ink.*

val LocalPad = compositionLocalOf<Dp> { 16.dp }
val LocalAnimations = compositionLocalOf { true }

/** Тёмная схема «ink machine» из ČEZAR Devices. */
@Composable
fun CezarTheme(colorful: Boolean, scale: Float = 1f, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val scaled = Density(density.density * scale, density.fontScale)
    val palette = inkPalette(dark = true, colorful = colorful)
    val text = Color(0xFFECEAF0)
    val background = Color(0xFF222126)
    val scheme = darkColorScheme(
        primary = if (colorful) Color(0xFFCBBFE6) else Color(0xFFE6E4EA),
        onPrimary = palette.oil,
        primaryContainer = if (colorful) Color(0xFF4A4160) else Color(0xFF45434C),
        onPrimaryContainer = text,
        secondaryContainer = if (colorful) Color(0xFF4A4160) else Color(0xFF45434C),
        onSecondaryContainer = text,
        background = background,
        onBackground = text,
        surface = background,
        onSurface = text,
        surfaceVariant = Color(0xFF322F39),
        onSurfaceVariant = Color(0xFFB0ADB9),
        surfaceContainerHighest = Color(0xFF1E1D23),
        outline = Color(0xFF77727F),
        outlineVariant = Color(0xFF45424D),
    )
    val shapes = Shapes(
        extraSmall = RoundedCornerShape(12.dp),
        small = RoundedCornerShape(18.dp),
        medium = RoundedCornerShape(24.dp),
        large = RoundedCornerShape(30.dp),
        extraLarge = RoundedCornerShape(36.dp),
    )
    val sway = remember { InkSway() }
    val touch = remember { InkTouch() }
    CompositionLocalProvider(
        LocalDensity provides scaled,
        LocalInk provides true,
        LocalInkPalette provides palette,
        LocalInkSway provides sway,
        LocalInkTouch provides touch,
    ) {
        MaterialTheme(colorScheme = scheme, shapes = shapes) {
            // Surface задаёт цвет текста: без него он рисовался чёрным по чёрному.
            Surface(
                Modifier.fillMaxSize().trackInkSway(sway).trackInkTouch(touch),
                color = scheme.background,
                contentColor = scheme.onBackground,
            ) {
                val wave = rememberWavePhase(3600)
                CompositionLocalProvider(LocalInkWave provides wave, content = content)
            }
        }
    }
}
