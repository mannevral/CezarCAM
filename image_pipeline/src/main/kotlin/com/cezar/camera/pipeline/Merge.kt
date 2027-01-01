package com.cezar.camera.pipeline

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

object Merge {
    /**
     * Временное шумоподавление: усредняет выровненные кадры одной экспозиции.
     * Там, где кадр расходится с эталоном (движение), его вес падает до нуля.
     * frames[0] — эталон; все полосы одного размера.
     */
    fun temporal(frames: List<IntArray>, width: Int, height: Int): IntArray {
        val ref = frames[0]
        val lumas = frames.map { f -> IntArray(f.size) { luma(f[it]) } }
        return IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            var r = ((ref[i] shr 16) and 255).toFloat()
            var g = ((ref[i] shr 8) and 255).toFloat()
            var b = (ref[i] and 255).toFloat()
            var sum = 1f
            for (k in 1 until frames.size) {
                var diff = 0
                var n = 0
                for (oy in -1..1) for (ox in -1..1) {
                    val xx = x + ox
                    val yy = y + oy
                    if (xx in 0 until width && yy in 0 until height) {
                        diff += lumas[k][yy * width + xx] - lumas[0][yy * width + xx]
                        n++
                    }
                }
                val w = 1f - abs(diff.toFloat() / n) / 18f
                if (w > 0f) {
                    val c = frames[k][i]
                    r += w * ((c shr 16) and 255)
                    g += w * ((c shr 8) and 255)
                    b += w * (c and 255)
                    sum += w
                }
            }
            rgb(r / sum, g / sum, b / sum)
        }
    }

    /**
     * Карты весов для слияния экспозиций (по хорошо экспонированным участкам),
     * считаются в низком разрешении. [ratios] — экспозиция кадра относительно эталона.
     */
    fun fusionWeights(low: List<Gray>, ratios: List<Float>): List<Gray> {
        val ref = low[0]
        val raw = low.mapIndexed { k, g ->
            val expected = ratios[k].pow(1f / 2.2f)
            Gray(g.width, g.height, FloatArray(g.data.size) { i ->
                val v = g.data[i]
                var w = exp(-(v - 0.5f) * (v - 0.5f) / (2 * 0.2f * 0.2f)) + 0.001f
                // Подавление «призраков»: кадр не согласуется с эталоном там, где оба не обрезаны.
                val r = ref.data[i]
                if (k > 0 && r in 0.08f..0.92f && v in 0.08f..0.92f &&
                    abs(v - (r * expected).coerceAtMost(1f)) > 0.18f
                ) w *= 0.05f
                w
            })
        }.map { it.blurred(2) }
        val total = FloatArray(ref.data.size) { i -> raw.fold(0f) { s, g -> s + g.data[i] } }
        return raw.map { g -> Gray(g.width, g.height, FloatArray(total.size) { g.data[it] / total[it] }) }
    }

    /** Слияние полосы, начинающейся со строки [top] полного кадра высотой [fullHeight]. */
    fun fuse(frames: List<IntArray>, weights: List<Gray>, width: Int, top: Int, fullHeight: Int): IntArray =
        IntArray(frames[0].size) { i ->
            val u = (i % width + 0.5f) / width
            val v = (top + i / width + 0.5f) / fullHeight
            var r = 0f
            var g = 0f
            var b = 0f
            var sum = 0f
            for (k in frames.indices) {
                val w = weights[k].sample(u, v)
                val c = frames[k][i]
                r += w * ((c shr 16) and 255)
                g += w * ((c shr 8) and 255)
                b += w * (c and 255)
                sum += w
            }
            rgb(r / sum, g / sum, b / sum)
        }
}
