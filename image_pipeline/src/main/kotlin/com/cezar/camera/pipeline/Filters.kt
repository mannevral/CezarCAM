package com.cezar.camera.pipeline

/**
 * Цветовые профили ČEZAR. Это обычная цветокоррекция (не нейросеть) «в духе» известных камер,
 * а не официальные профили производителей.
 */
enum class Filter(
    val title: String,
    val note: String,
    /** Яркость на входе 0, ¼, ½, ¾, 1 превращается в эти значения. */
    private val curve: FloatArray = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
    private val saturation: Float = 1f,
    private val gain: FloatArray = floatArrayOf(1f, 1f, 1f),
    /** Подкрашивание теней и светов в уровнях 0..255. */
    private val shadow: FloatArray = floatArrayOf(0f, 0f, 0f),
    private val light: FloatArray = floatArrayOf(0f, 0f, 0f),
    private val vignette: Float = 0f,
) {
    NONE("Без фильтра", "цвета камеры"),
    H_NATURAL(
        "H · Natural", "в духе Hasselblad: мягкие света, тёплая кожа",
        floatArrayOf(0.01f, 0.258f, 0.52f, 0.76f, 0.98f), 1.02f, floatArrayOf(1.025f, 1f, 0.97f),
    ),
    L_CLASSIC(
        "L · Classic", "в духе Leica: плотные тени, сдержанный цвет",
        floatArrayOf(0f, 0.205f, 0.495f, 0.775f, 0.98f), 0.9f, floatArrayOf(1.035f, 1f, 0.945f), vignette = 0.28f,
    ),
    L_MONO(
        "L · Mono", "контрастное чёрно-белое",
        floatArrayOf(0f, 0.18f, 0.5f, 0.81f, 1f), 0f, vignette = 0.3f,
    ),
    Z_CRISP(
        "Z · Crisp", "в духе Zeiss: контраст и чистый холодный цвет",
        floatArrayOf(0f, 0.22f, 0.5f, 0.785f, 1f), 1.14f, floatArrayOf(0.98f, 1f, 1.035f),
    ),
    FILM(
        "Film 400", "плёнка: приподнятые тени, тёплые света",
        floatArrayOf(0.055f, 0.275f, 0.52f, 0.74f, 0.95f), 0.88f, floatArrayOf(1.03f, 1f, 0.95f),
        floatArrayOf(0f, 5f, 4f), floatArrayOf(7f, 2f, -6f), 0.15f,
    ),
    CINEMA(
        "Cinema", "бирюзовые тени, оранжевые света",
        floatArrayOf(0.02f, 0.23f, 0.49f, 0.75f, 0.97f), 0.96f,
        shadow = floatArrayOf(-10f, 3f, 12f), light = floatArrayOf(12f, 2f, -12f), vignette = 0.2f,
    ),
    RETRO(
        "Retro 2000", "цифромыльница: яркий цвет и лиловые тени",
        floatArrayOf(0.065f, 0.3f, 0.555f, 0.79f, 0.975f), 1.18f,
        shadow = floatArrayOf(6f, 0f, 10f), vignette = 0.22f,
    );

    private val table by lazy {
        FloatArray(256) {
            val x = it / 255f * 4
            val i = x.toInt().coerceAtMost(3)
            (curve[i] + (curve[i + 1] - curve[i]) * (x - i)) * 255f
        }
    }

    /**
     * Матрица 4×5 для живого предпросмотра (формат android.graphics.ColorMatrix).
     * Приближённая: без виньетки и подкраски теней.
     */
    fun previewMatrix(): FloatArray {
        val slope = (curve[3] - curve[1]) * 2
        val offset = (curve[2] - 0.5f * slope) * 255f
        val weights = floatArrayOf(0.213f, 0.715f, 0.072f)
        val out = FloatArray(20)
        for (row in 0..2) {
            for (col in 0..2) {
                out[row * 5 + col] = (weights[col] * (1 - saturation) + if (row == col) saturation else 0f) *
                    gain[row] * slope
            }
            out[row * 5 + 4] = offset * gain[row]
        }
        out[18] = 1f
        return out
    }

    /** Изменяет полосу кадра на месте. */
    fun apply(px: IntArray, width: Int, top: Int, fullHeight: Int) {
        if (this == NONE) return
        val cx = width / 2f
        val cy = fullHeight / 2f
        val radius = cx * cx + cy * cy
        for (i in px.indices) {
            val c = px[i]
            var r = ((c shr 16) and 255).toFloat()
            var g = ((c shr 8) and 255).toFloat()
            var b = (c and 255).toFloat()
            val grey = 0.213f * r + 0.715f * g + 0.072f * b
            r = grey + (r - grey) * saturation
            g = grey + (g - grey) * saturation
            b = grey + (b - grey) * saturation
            // Кривая действует на яркость, оттенок сохраняется.
            val y = (0.213f * r + 0.715f * g + 0.072f * b).coerceIn(0f, 255f)
            val delta = table[(y + 0.5f).toInt()] - y
            r = (r + delta) * gain[0]
            g = (g + delta) * gain[1]
            b = (b + delta) * gain[2]
            val bright = y / 255f
            val dark = (1 - bright) * (1 - bright)
            val high = bright * bright
            r += shadow[0] * dark + light[0] * high
            g += shadow[1] * dark + light[1] * high
            b += shadow[2] * dark + light[2] * high
            if (vignette > 0f) {
                val dx = i % width - cx
                val dy = top + i / width - cy
                val d = (dx * dx + dy * dy) / radius
                val k = 1f - vignette * d * d
                r *= k
                g *= k
                b *= k
            }
            px[i] = rgb(r, g, b)
        }
    }
}
