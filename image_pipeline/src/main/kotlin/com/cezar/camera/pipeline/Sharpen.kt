package com.cezar.camera.pipeline

import kotlin.math.abs

/** Чёткость: нерезкая маска по яркости. Обычный алгоритм, не нейросеть. */
object Sharpen {
    const val MARGIN = 2
    private val kernel = intArrayOf(1, 4, 6, 4, 1)

    /**
     * [src] — полоса из [rows] строк вместе с соседними для размытия.
     * Возвращает строки [from] until [from] + [count].
     */
    fun apply(src: IntArray, width: Int, rows: Int, from: Int, count: Int, amount: Float): IntArray {
        val y = IntArray(src.size)
        val across = IntArray(src.size)
        Parallel.rows(rows) { first, last ->
            for (k in first * width until last * width) y[k] = luma(src[k])
        }
        Parallel.rows(rows) { first, last -> for (j in first until last) for (i in 0 until width) {
            var s = 0
            for (k in -2..2) s += kernel[k + 2] * y[j * width + (i + k).coerceIn(0, width - 1)]
            across[j * width + i] = s
        } }
        val out = IntArray(width * count)
        Parallel.rows(count) { first, last -> for (j in first until last) for (i in 0 until width) {
            val row = from + j
            var s = 0
            for (k in -2..2) s += kernel[k + 2] * across[(row + k).coerceIn(0, rows - 1) * width + i]
            val c = src[row * width + i]
            val detail = y[row * width + i] - s / 256f
            // Слабые отличия — это шум; сильные ограничены, чтобы не было ореолов.
            val add = if (abs(detail) < 1.5f) 0f else (detail * amount * 1.8f).coerceIn(-28f, 28f)
            out[j * width + i] = rgb(
                ((c shr 16) and 255) + add,
                ((c shr 8) and 255) + add,
                (c and 255) + add,
            )
        } }
        return out
    }
}
