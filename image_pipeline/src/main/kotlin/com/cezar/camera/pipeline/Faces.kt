package com.cezar.camera.pipeline

/** Лицо в координатах входа детектора. */
data class Face(val x: Float, val y: Float, val w: Float, val h: Float, val score: Float)

/** Разбор выходов YuNet (OpenCV Zoo): по три карты cls/obj/bbox для шагов 8, 16, 32. */
object YuNet {
    fun decode(outputs: Map<String, FloatArray>, size: Int, threshold: Float = 0.7f): List<Face> {
        val found = mutableListOf<Face>()
        for (stride in intArrayOf(8, 16, 32)) {
            val cls = outputs.getValue("cls_$stride")
            val obj = outputs.getValue("obj_$stride")
            val box = outputs.getValue("bbox_$stride")
            val cols = size / stride
            for (i in 0 until cols * cols) {
                val score = kotlin.math.sqrt(cls[i].coerceIn(0f, 1f) * obj[i].coerceIn(0f, 1f))
                if (score < threshold) continue
                val cx = (i % cols + box[4 * i]) * stride
                val cy = (i / cols + box[4 * i + 1]) * stride
                val w = kotlin.math.exp(box[4 * i + 2]) * stride
                val h = kotlin.math.exp(box[4 * i + 3]) * stride
                found += Face(cx - w / 2, cy - h / 2, w, h, score)
            }
        }
        val kept = mutableListOf<Face>()
        for (f in found.sortedByDescending { it.score }) if (kept.none { overlap(it, f) > 0.3f }) kept += f
        return kept
    }

    private fun overlap(a: Face, b: Face): Float {
        val w = maxOf(0f, minOf(a.x + a.w, b.x + b.w) - maxOf(a.x, b.x))
        val h = maxOf(0f, minOf(a.y + a.h, b.y + b.h) - maxOf(a.y, b.y))
        return w * h / (a.w * a.h + b.w * b.h - w * h)
    }
}
