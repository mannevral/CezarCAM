package com.cezar.camera.pipeline

/**
 * Выравнивание по сдвигу (median threshold bitmap, G. Ward): устойчиво к разной экспозиции.
 * Исправляет только смещение кадра, но не поворот и не движение объектов.
 */
object Align {
    class Plane(val width: Int, val height: Int, val data: ByteArray)

    private fun half(p: Plane): Plane {
        val w = p.width / 2
        val h = p.height / 2
        val out = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = 2 * y * p.width + 2 * x
            out[y * w + x] = (((p.data[i].toInt() and 255) + (p.data[i + 1].toInt() and 255) +
                (p.data[i + p.width].toInt() and 255) + (p.data[i + p.width + 1].toInt() and 255)) / 4).toByte()
        }
        return Plane(w, h, out)
    }

    private fun median(p: Plane): Int {
        val hist = IntArray(256)
        for (b in p.data) hist[b.toInt() and 255]++
        var acc = 0
        for (i in 0..255) {
            acc += hist[i]
            if (acc * 2 >= p.data.size) return i
        }
        return 128
    }

    private fun pyramid(p: Plane): List<Plane> {
        val list = mutableListOf(p)
        while (list.size < 7 && minOf(list.last().width, list.last().height) >= 32) list += half(list.last())
        return list
    }

    /** Возвращает (dx, dy): пиксель (x, y) эталона соответствует (x+dx, y+dy) в кадре. */
    fun offset(reference: Plane, frame: Plane): Pair<Int, Int> {
        val a = pyramid(reference)
        val b = pyramid(frame)
        var dx = 0
        var dy = 0
        for (level in a.indices.reversed()) {
            dx *= 2
            dy *= 2
            val r = a[level]
            val f = b[level]
            val mr = median(r)
            val mf = median(f)
            val stride = maxOf(1, minOf(r.width, r.height) / 400)
            var best = Long.MAX_VALUE
            var bx = dx
            var by = dy
            for (oy in dy - 1..dy + 1) for (ox in dx - 1..dx + 1) {
                var errors = 0L
                var total = 0L
                var y = 2
                while (y < r.height - 2) {
                    var x = 2
                    while (x < r.width - 2) {
                        val xx = x + ox
                        val yy = y + oy
                        if (xx in 0 until f.width && yy in 0 until f.height) {
                            val v = r.data[y * r.width + x].toInt() and 255
                            val w = f.data[yy * f.width + xx].toInt() and 255
                            // Пиксели около медианы шумят и в расчёт не идут.
                            if (kotlin.math.abs(v - mr) > 4) {
                                total++
                                if ((v > mr) != (w > mf)) errors++
                            }
                        }
                        x += stride
                    }
                    y += stride
                }
                val score = if (total == 0L) Long.MAX_VALUE else errors * 1_000_000 / total
                if (score < best || (score == best && ox == dx && oy == dy)) {
                    best = score
                    bx = ox
                    by = oy
                }
            }
            dx = bx
            dy = by
        }
        return dx to dy
    }
}
