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
     * Возвращает, сколько тайлов пропущено как не содержащие деталей.
     */
    fun run(
        src: PixelSource,
        dstWidth: Int,
        dstHeight: Int,
        sink: PixelSink,
        model: TileModel,
        strength: Float,
        /** Тайлы без единой чёткой границы (небо, стена, размытый фон) в сеть не идут. */
        skipFlat: Boolean = false,
        beforeTile: (done: Int, total: Int) -> Unit,
    ): Int {
        val core = model.tile - 2 * model.pad
        val cols = (src.width + core - 1) / core
        val rows = (src.height + core - 1) / core
        val sx = dstWidth.toFloat() / src.width
        val sy = dstHeight.toFloat() / src.height
        val t = model.tile
        val pixels = IntArray(t * t)
        val input = FloatArray(3 * t * t)
        // Сначала вся карта: соседу пропущенного тайла нужно знать о нём заранее.
        val flat = BooleanArray(cols * rows)
        if (skipFlat) for (row in 0 until rows) for (col in 0 until cols) {
            readClamped(src, col * core - model.pad, row * core - model.pad, t, pixels)
            flat[row * cols + col] = !hasDetail(pixels, t, model.pad)
        }
        val ramp = minOf(24, core / 4).toFloat()
        val total = flat.count { !it }
        var done = 0
        for (row in 0 until rows) for (col in 0 until cols) {
            val skip = flat[row * cols + col]
            if (!skip) beforeTile(done++, total)
            val x0 = col * core
            val y0 = row * core
            val ox = x0 - model.pad
            val oy = y0 - model.pad
            val dx0 = (x0 * sx).roundToInt()
            val dy0 = (y0 * sy).roundToInt()
            val dx1 = (minOf(src.width, x0 + core) * sx).roundToInt()
            val dy1 = (minOf(src.height, y0 + core) * sy).roundToInt()
            val w = dx1 - dx0
            val h = dy1 - dy0
            if (w <= 0 || h <= 0) continue
            readClamped(src, ox, oy, t, pixels)
            if (!skip) for (i in 0 until t * t) {
                val c = pixels[i]
                input[i] = ((c shr 16) and 255) / 255f
                input[t * t + i] = ((c shr 8) and 255) / 255f
                input[2 * t * t + i] = (c and 255) / 255f
            }
            val output = if (skip) null else model.run(input)
            // Пропущенные соседи: возле них результат сети плавно сходит на нет.
            val near = ArrayList<Pair<Int, Int>>()
            if (!skip) for (j in -1..1) for (i in -1..1) {
                val c = col + i
                val r = row + j
                if (c in 0 until cols && r in 0 until rows && flat[r * cols + c]) near.add(i to j)
            }
            val out = IntArray(w * h)
            val side = t * model.scale
            Parallel.rows(h) { first, last ->
                val color = FloatArray(3)
                val plain = FloatArray(3)
                for (y in first until last) for (x in 0 until w) {
                    val px = (dx0 + x + 0.5f) / sx
                    val py = (dy0 + y + 0.5f) / sy
                    var weight = strength
                    for ((i, j) in near) {
                        val ax = if (i < 0) px - x0 else if (i > 0) x0 + core - px else 0f
                        val ay = if (j < 0) py - y0 else if (j > 0) y0 + core - py else 0f
                        val distance = kotlin.math.sqrt(maxOf(0f, ax) * maxOf(0f, ax) + maxOf(0f, ay) * maxOf(0f, ay))
                        weight = minOf(weight, strength * distance / ramp)
                    }
                    if (output == null || weight < 1f) bilinear(pixels, t, px - ox - 0.5f, py - oy - 0.5f, plain)
                    if (output == null) {
                        out[y * w + x] = rgb(plain[0] * 255f, plain[1] * 255f, plain[2] * 255f)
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
                    if (weight < 1f) {
                        r = plain[0] + (r - plain[0]) * weight
                        g = plain[1] + (g - plain[1]) * weight
                        b = plain[2] + (b - plain[2]) * weight
                    }
                    out[y * w + x] = rgb(r * 255f, g * 255f, b * 255f)
                }
            }
            sink.write(dx0, dy0, w, h, out)
        }
        return cols * rows - total
    }

    /** Есть ли в середине тайла хоть немного чётких границ. Усреднение 2×2 гасит шум. */
    private fun hasDetail(pixels: IntArray, side: Int, pad: Int): Boolean {
        val n = (side - 2 * pad) / 2
        val blocks = IntArray(n * n) {
            val x = pad + it % n * 2
            val y = pad + it / n * 2
            (luma(pixels[y * side + x]) + luma(pixels[y * side + x + 1]) +
                luma(pixels[(y + 1) * side + x]) + luma(pixels[(y + 1) * side + x + 1])) / 4
        }
        var sharp = 0
        for (y in 0 until n - 1) for (x in 0 until n - 1) {
            val c = blocks[y * n + x]
            if (kotlin.math.abs(c - blocks[y * n + x + 1]) > 6 || kotlin.math.abs(c - blocks[(y + 1) * n + x]) > 6) sharp++
        }
        return sharp > n * n / 200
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
