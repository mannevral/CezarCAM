package com.cezar.camera

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.cezar.camera.ink.LocalInkPalette
import com.cezar.camera.ink.rememberWavePhase
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val TwoPi = (2 * PI).toFloat()

/** Нижняя панель из «нефти» с волнистым верхним краем. */
fun Modifier.inkFooter(): Modifier = composed {
    val phase = rememberWavePhase()
    val oil = LocalInkPalette.current.oil
    drawBehind {
        val path = Path().apply {
            moveTo(0f, size.height)
            lineTo(size.width, size.height)
            for (i in 72 downTo 0) {
                val x = size.width * i / 72
                val k = x / size.width * TwoPi
                lineTo(x, 6.dp.toPx() + sin(k * 1.3f - phase.value) * 4.dp.toPx() + sin(k * 2.7f + phase.value * 2f) * 2.dp.toPx())
            }
            close()
        }
        drawPath(path, oil)
    }.padding(top = 14.dp)
}

/** Кнопка-капля. */
@Composable
fun Pill(text: String, selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.clip(CircleShape)
            .background(if (selected) colors.primary else colors.surfaceVariant)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (selected) colors.onPrimary else colors.onSurface, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** Затвор: живая капля в волнистом кольце. Красная в режиме видео. */
@Composable
fun Shutter(video: Boolean, recording: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val phase = rememberWavePhase(2600)
    val color = if (video) Color(0xFFE5484D) else MaterialTheme.colorScheme.primary
    Canvas(modifier.size(76.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick)) {
        fun blob(radius: Float, wobble: Float, waves: Int, shift: Float) = Path().apply {
            for (i in 0..90) {
                val a = i * TwoPi / 90
                val r = radius + wobble * sin(a * waves + phase.value + shift)
                val x = center.x + r * cos(a)
                val y = center.y + r * sin(a)
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
        drawPath(blob(34.dp.toPx(), 2.dp.toPx(), 5, 0f), color, style = Stroke(3.dp.toPx()))
        if (recording) {
            val half = 14.dp.toPx()
            drawRoundRect(
                color,
                topLeft = center.copy(x = center.x - half, y = center.y - half),
                size = androidx.compose.ui.geometry.Size(half * 2, half * 2),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx()),
            )
        } else {
            drawPath(blob(26.dp.toPx(), 1.5.dp.toPx(), 3, 2f), color)
        }
    }
}
