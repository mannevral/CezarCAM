package com.cezar.camera.pipeline

/** Без Android-типов: алгоритмы проверяются обычными тестами на компьютере. */
class Gray(val width: Int, val height: Int, val data: FloatArray = FloatArray(width * height)) {
    operator fun get(x: Int, y: Int) = data[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)]

    /** Билинейная выборка по нормированным координатам 0..1. */
    fun sample(u: Float, v: Float): Float {
        val x = u * width - 0.5f
        val y = v * height - 0.5f
        val x0 = kotlin.math.floor(x).toInt()
        val y0 = kotlin.math.floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        val top = this[x0, y0] * (1 - fx) + this[x0 + 1, y0] * fx
        val bottom = this[x0, y0 + 1] * (1 - fx) + this[x0 + 1, y0 + 1] * fx
        return top * (1 - fy) + bottom * fy
    }

    /** Два прохода прямоугольного размытия, окно (2r+1). */
    fun blurred(r: Int): Gray {
        val tmp = Gray(width, height)
        val out = Gray(width, height)
        for (y in 0 until height) for (x in 0 until width) {
            var s = 0f
            for (k in -r..r) s += this[x + k, y]
            tmp.data[y * width + x] = s / (2 * r + 1)
        }
        for (y in 0 until height) for (x in 0 until width) {
            var s = 0f
            for (k in -r..r) s += tmp[x, y + k]
            out.data[y * width + x] = s / (2 * r + 1)
        }
        return out
    }
}

fun luma(c: Int): Int = (((c shr 16) and 255) * 54 + ((c shr 8) and 255) * 183 + (c and 255) * 19) shr 8

fun rgb(r: Float, g: Float, b: Float): Int =
    (255 shl 24) or (clamp255(r) shl 16) or (clamp255(g) shl 8) or clamp255(b)

private fun clamp255(v: Float) = if (v <= 0f) 0 else if (v >= 255f) 255 else (v + 0.5f).toInt()

/** Уменьшенная яркостная карта 0..1 (усреднение блоков). */
fun lowRes(pixels: IntArray, width: Int, height: Int, maxSide: Int = 256): Gray {
    val step = maxOf(1, maxOf(width, height) / maxSide)
    val out = Gray(maxOf(1, width / step), maxOf(1, height / step))
    for (y in 0 until out.height) for (x in 0 until out.width) {
        var sum = 0
        var n = 0
        var yy = y * step
        while (yy < minOf(height, (y + 1) * step)) {
            var xx = x * step
            while (xx < minOf(width, (x + 1) * step)) {
                sum += luma(pixels[yy * width + xx])
                n++
                xx += 2
            }
            yy += 2
        }
        out.data[y * out.width + x] = sum / (255f * maxOf(1, n))
    }
    return out
}
