package com.cezar.camera.pipeline

/** Значения 0..1, кроме saturation/contrast/warmth, где 0 — без изменений, диапазон -1..1. */
data class Look(
    val shadows: Float = 0f,
    val highlights: Float = 0f,
    val localContrast: Float = 0f,
    val saturation: Float = 0f,
    val contrast: Float = 0f,
    val warmth: Float = 0f,
) {
    val isNeutral get() = this == Look()
}

/** Обычная тональная обработка, не нейросеть. */
object Tone {
    /** [base] — размытая яркостная карта всего кадра. Изменяет полосу на месте. */
    fun apply(px: IntArray, width: Int, top: Int, fullHeight: Int, base: Gray, look: Look) {
        for (i in px.indices) {
            val c = px[i]
            var r = ((c shr 16) and 255).toFloat()
            var g = ((c shr 8) and 255).toFloat()
            var b = (c and 255).toFloat()
            val local = base.sample((i % width + 0.5f) / width, (top + i / width + 0.5f) / fullHeight)
            val y = luma(c) / 255f
            var ny = y
            // Подъём теней: гамма-кривая сохраняет чёрный и белый.
            val dark = (1f - local * 2f).coerceAtLeast(0f)
            ny += look.shadows * dark * (kotlin.math.sqrt(y) - y) * 0.9f
            val bright = ((local - 0.55f) / 0.45f).coerceAtLeast(0f)
            ny -= look.highlights * bright * y * (1f - y) * 0.8f + look.highlights * bright * y * 0.06f
            ny += look.localContrast * (y - local) * 0.35f
            ny += look.contrast * (ny - 0.5f) * ny.coerceIn(0f, 1f) * (1f - ny).coerceAtLeast(0f) * 2f
            val gain = if (y < 0.004f) 1f else (ny.coerceIn(0f, 1f) / y).coerceAtMost(3f)
            r *= gain
            g *= gain
            b *= gain
            val grey = 0.213f * r + 0.715f * g + 0.072f * b
            val sat = 1f + look.saturation * 0.5f
            r = grey + (r - grey) * sat
            g = grey + (g - grey) * sat
            b = grey + (b - grey) * sat
            r *= 1f + look.warmth * 0.08f
            b *= 1f - look.warmth * 0.08f
            px[i] = rgb(r, g, b)
        }
    }
}
