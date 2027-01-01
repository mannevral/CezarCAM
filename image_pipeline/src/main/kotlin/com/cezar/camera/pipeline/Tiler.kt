package com.cezar.camera.pipeline

import kotlin.math.floor
import kotlin.math.roundToInt

/** Нейросеть «квадратный тайл -> тайл в [scale] раз больше», данные NCHW 0..1. */
interface TileModel {
    val tile: Int
    val pad: Int
    val scale: Int
    fun run(input: FloatArray): FloatArray
}

interface PixelSource {
    val width: Int
    val height: Int
    fun read(x: Int, y: Int, w: Int, h: Int, out: IntArray)
}

fun interface PixelSink {
    fun write(x: Int, y: Int, w: Int, h: Int, pixels: IntArray)
}

object Tiler {
    /**
     * Обрабатывает кадр по частям. Каждый тайл берётся с запасом [TileModel.pad] пикселей
     * контекста, а в результат идёт только его середина, поэтому швов нет.
     */
    fun run(
        src: PixelSource,
        dstWidth: Int,
        dstHeight: Int,
        sink: PixelSink,
        model: TileModel,
        strength: Float,
        /** Тайлы со стандартным отклонением яркости ниже порога (небо, ровная стена) в сеть не идут. */
        skipFlat: Float = 0f,
        beforeTile: (done: Int, total: Int) -> Unit,
    ) {
        val core = model.tile - 2 * model.pad
        val cols = (src.width + core - 1) / core
        val rows = (src.height + core - 1) / core
        val sx = dstWidth.toFloat() / src.width
        val sy = dstHeight.toFloat() / src.height
        val t = model.tile
        val pixels = IntArray(t * t)
        val input = FloatArray(3 * t * t)
        var done = 0
        for (row in 0 until rows) for (col in 0 until cols) {
            beforeTile(done++, cols * rows)
            val x0 = col * core
            val y0 = row * core
            val ox = x0 - model.pad
            val oy = y0 - model.pad
            readClamped(src, ox, oy, t, pixels)
            val flat = skipFlat > 0f && deviation(pixels) < skipFlat
            if (!flat) for (i in 0 until t * t) {
                val c = pixels[i]
                input[i] = ((c shr 16) and 255) / 255f
                input[t * t + i] = ((c shr 8) and 255) / 255f
                input[2 * t * t + i] = (c and 255) / 255f
            }
            val output = if (flat) null else model.run(input)
            val dx0 = (x0 * sx).roundToInt()
            val dy0 = (y0 * sy).roundToInt()
            val dx1 = (minOf(src.width, x0 + core) * sx).roundToInt()
            val dy1 = (minOf(src.height, y0 + core) * sy).roundToInt()
            val w = dx1 - dx0
            val h = dy1 - dy0
            if (w <= 0 || h <= 0) continue
            val out = IntArray(w * h)
            val side = t * model.scale
            val color = FloatArray(3)
            for (y in 0 until h) for (x in 0 until w) {
                if (output == null) {
                    bilinear(pixels, t, (dx0 + x + 0.5f) / sx - ox - 0.5f, (dy0 + y + 0.5f) / sy - oy - 0.5f, color)
                    out[y * w + x] = rgb(color[0] * 255f, color[1] * 255f, color[2] * 255f)
                    continue
                }
                // Площадь выходного пикселя в координатах результата модели.
                val left = ((dx0 + x) / sx - ox) * model.scale
                val right = ((dx0 + x + 1) / sx - ox) * model.scale
                val top = ((dy0 + y) / sy - oy) * model.scale
                val bottom = ((dy0 + y + 1) / sy - oy) * model.scale
                // Крупнее, чем умеет модель: интерполяция, иначе появятся квадратики.
                if (sx > model.scale * 1.01f) sample(output, side, (left + right) / 2 - 0.5f, (top + bottom) / 2 - 0.5f, color)
                else area(output, side, left, right, top, bottom, color)
                var r = color[0]
                var g = color[1]
                var b = color[2]
                if (strength < 1f) {
                    bilinear(pixels, t, (dx0 + x + 0.5f) / sx - ox - 0.5f, (dy0 + y + 0.5f) / sy - oy - 0.5f, color)
                    r = color[0] + (r - color[0]) * strength
                    g = color[1] + (g - color[1]) * strength
                    b = color[2] + (b - color[2]) * strength
                }
                out[y * w + x] = rgb(r * 255f, g * 255f, b * 255f)
            }
            sink.write(dx0, dy0, w, h, out)
        }
    }

    private fun readClamped(src: PixelSource, x: Int, y: Int, size: Int, out: IntArray) {
        val left = maxOf(0, x)
        val top = maxOf(0, y)
        val w = minOf(src.width, x + size) - left
        val h = minOf(src.height, y + size) - top
        val part = IntArray(w * h)
        src.read(left, top, w, h, part)
        for (j in 0 until size) {
            val sy = (y + j - top).coerceIn(0, h - 1)
            for (i in 0 until size) out[j * size + i] = part[sy * w + (x + i - left).coerceIn(0, w - 1)]
        }
    }

    private fun deviation(pixels: IntArray): Float {
        var sum = 0.0
        var squares = 0.0
        var n = 0
        for (i in pixels.indices step 3) {
            val y = luma(pixels[i]).toDouble()
            sum += y
            squares += y * y
            n++
        }
        val mean = sum / n
        return kotlin.math.sqrt(maxOf(0.0, squares / n - mean * mean)).toFloat()
    }

    private fun sample(data: FloatArray, side: Int, x: Float, y: Float, out: FloatArray) {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        out.fill(0f)
        for (j in 0..1) for (i in 0..1) {
            val w = (if (i == 0) 1 - fx else fx) * (if (j == 0) 1 - fy else fy)
            val k = (y0 + j).coerceIn(0, side - 1) * side + (x0 + i).coerceIn(0, side - 1)
            for (c in 0..2) out[c] += w * data[c * side * side + k].coerceIn(0f, 1f)
        }
    }

    private fun area(data: FloatArray, side: Int, l: Float, r: Float, t: Float, b: Float, out: FloatArray) {
        var c0 = 0f
        var c1 = 0f
        var c2 = 0f
        var total = 0f
        var y = floor(t + 1e-3f).toInt()
        while (y < b - 1e-3f) {
            val wy = minOf(b, y + 1f) - maxOf(t, y.toFloat())
            var x = floor(l + 1e-3f).toInt()
            while (x < r - 1e-3f) {
                val w = wy * (minOf(r, x + 1f) - maxOf(l, x.toFloat()))
                val i = y.coerceIn(0, side - 1) * side + x.coerceIn(0, side - 1)
                c0 += w * data[i]
                c1 += w * data[side * side + i]
                c2 += w * data[2 * side * side + i]
                total += w
                x++
            }
            y++
        }
        out[0] = (c0 / total).coerceIn(0f, 1f)
        out[1] = (c1 / total).coerceIn(0f, 1f)
        out[2] = (c2 / total).coerceIn(0f, 1f)
    }

    private fun bilinear(px: IntArray, side: Int, x: Float, y: Float, out: FloatArray) {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        out.fill(0f)
        for (j in 0..1) for (i in 0..1) {
            val w = (if (i == 0) 1 - fx else fx) * (if (j == 0) 1 - fy else fy)
            val c = px[(y0 + j).coerceIn(0, side - 1) * side + (x0 + i).coerceIn(0, side - 1)]
            out[0] += w * ((c shr 16) and 255) / 255f
            out[1] += w * ((c shr 8) and 255) / 255f
            out[2] += w * (c and 255) / 255f
        }
    }
}
