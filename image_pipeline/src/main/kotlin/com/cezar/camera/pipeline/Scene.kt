package com.cezar.camera.pipeline

import kotlin.math.abs

/** Цветное изображение малого разрешения, каналы 0..1. */
class Small(val width: Int, val height: Int, val r: Gray, val g: Gray, val b: Gray) {
    companion object {
        fun of(px: IntArray, width: Int, height: Int): Small {
            fun channel(shift: Int) = Gray(width, height, FloatArray(width * height) { ((px[it] shr shift) and 255) / 255f })
            return Small(width, height, channel(16), channel(8), channel(0))
        }
    }

    fun luma() = Gray(width, height, FloatArray(width * height) { 0.213f * r.data[it] + 0.715f * g.data[it] + 0.072f * b.data[it] })
}

/** Маски по цвету. Это правила, а не нейросеть. */
object ColorMasks {
    /** Небо: голубое или белёсое и связанное с одним из краёв кадра. [top] — где в кадре верх. */
    fun sky(s: Small, top: Side): Gray {
        val w = s.width
        val h = s.height
        val y = s.luma()
        val candidate = BooleanArray(w * h) { i ->
            val r = s.r.data[i]
            val g = s.g.data[i]
            val b = s.b.data[i]
            val blue = b > 0.4f && b - r > 0.07f && b >= g - 0.02f
            val pale = y.data[i] > 0.72f && maxOf(r, g, b) - minOf(r, g, b) < 0.1f
            blue || pale
        }
        val out = Gray(w, h)
        val queue = ArrayDeque<Int>()
        fun visit(i: Int) {
            if (candidate[i] && out.data[i] == 0f) {
                out.data[i] = 1f
                queue.add(i)
            }
        }
        when (top) {
            Side.TOP -> for (x in 0 until w) visit(x)
            Side.BOTTOM -> for (x in 0 until w) visit((h - 1) * w + x)
            Side.LEFT -> for (row in 0 until h) visit(row * w)
            Side.RIGHT -> for (row in 0 until h) visit(row * w + w - 1)
        }
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst()
            if (i % w > 0) visit(i - 1)
            if (i % w < w - 1) visit(i + 1)
            if (i >= w) visit(i - w)
            if (i < w * (h - 1)) visit(i + w)
        }
        return out.blurred(2)
    }

    fun vegetation(s: Small): Gray = Gray(s.width, s.height, FloatArray(s.width * s.height) {
        val r = s.r.data[it]
        val g = s.g.data[it]
        val b = s.b.data[it]
        if (g > r * 1.04f && g > b * 1.15f && g - minOf(r, b) > 0.07f) 1f else 0f
    }).blurred(2)
}

enum class Side { TOP, BOTTOM, LEFT, RIGHT }

/** Уточнение грубой маски по краям яркости (guided filter, He et al.). */
fun guided(mask: Gray, guide: Gray, radius: Int, eps: Float = 1e-3f): Gray {
    fun mul(a: Gray, b: Gray) = Gray(a.width, a.height, FloatArray(a.data.size) { a.data[it] * b.data[it] })
    val meanI = guide.blurred(radius)
    val meanP = mask.blurred(radius)
    val corrI = mul(guide, guide).blurred(radius)
    val corrIp = mul(guide, mask).blurred(radius)
    val a = Gray(mask.width, mask.height, FloatArray(mask.data.size) {
        (corrIp.data[it] - meanI.data[it] * meanP.data[it]) / (corrI.data[it] - meanI.data[it] * meanI.data[it] + eps)
    })
    val b = Gray(mask.width, mask.height, FloatArray(mask.data.size) { meanP.data[it] - a.data[it] * meanI.data[it] })
    val ma = a.blurred(radius)
    val mb = b.blurred(radius)
    return Gray(mask.width, mask.height, FloatArray(mask.data.size) {
        (ma.data[it] * guide.data[it] + mb.data[it]).coerceIn(0f, 1f)
    })
}

/**
 * Размытый фон без ореолов: при размытии пиксели человека не участвуют,
 * поэтому его цвета не растекаются вокруг силуэта.
 */
fun backgroundBlur(s: Small, person: Gray, radius: Int): Small {
    val weight = Gray(s.width, s.height, FloatArray(s.width * s.height) {
        (1f - person.sample((it % s.width + 0.5f) / s.width, (it / s.width + 0.5f) / s.height)).coerceIn(0.001f, 1f)
    })
    var total = weight
    repeat(3) { total = total.blurred(radius) }
    fun channel(c: Gray): Gray {
        var v = Gray(s.width, s.height, FloatArray(c.data.size) { c.data[it] * weight.data[it] })
        repeat(3) { v = v.blurred(radius) }
        return Gray(s.width, s.height, FloatArray(c.data.size) { v.data[it] / total.data[it] })
    }
    return Small(s.width, s.height, channel(s.r), channel(s.g), channel(s.b))
}

/** Что и где менять; null или пустой список — этап выключен. */
class Regions(
    val sky: Gray? = null,
    val vegetation: Gray? = null,
    /** Рамки лиц в долях кадра 0..1. */
    val faces: List<Face> = emptyList(),
    val faceLift: List<Float> = emptyList(),
    val glare: Float = 0f,
    /** Размытая яркость всего кадра, нужна для бликов. */
    val base: Gray? = null,
    val person: Gray? = null,
    val background: Small? = null,
)

object Regional {
    /** Изменяет полосу на месте. */
    fun apply(px: IntArray, width: Int, top: Int, fullHeight: Int, regions: Regions) {
        for (i in px.indices) {
            val c = px[i]
            var r = ((c shr 16) and 255) / 255f
            var g = ((c shr 8) and 255) / 255f
            var b = (c and 255) / 255f
            val u = (i % width + 0.5f) / width
            val v = (top + i / width + 0.5f) / fullHeight

            regions.sky?.sample(u, v)?.takeIf { it > 0.01f }?.let { m ->
                // Небо: мягче яркие участки, чуть плотнее цвет.
                val y = 0.213f * r + 0.715f * g + 0.072f * b
                val gain = 1f - 0.1f * m * ((y - 0.5f) * 2f).coerceIn(0f, 1f)
                val sat = 1f + 0.12f * m
                r = (y + (r - y) * sat) * gain
                g = (y + (g - y) * sat) * gain
                b = (y + (b - y) * sat) * gain
            }
            regions.vegetation?.sample(u, v)?.takeIf { it > 0.01f }?.let { m ->
                val y = 0.213f * r + 0.715f * g + 0.072f * b
                val sat = 1f + 0.18f * m
                r = y + (r - y) * sat
                g = y + (g - y) * sat
                b = y + (b - y) * sat
            }
            for (k in regions.faces.indices) {
                val f = regions.faces[k]
                val dx = (u - f.x - f.w / 2) / (f.w * 0.75f)
                val dy = (v - f.y - f.h / 2) / (f.h * 0.75f)
                val d = dx * dx + dy * dy
                if (d >= 1f) continue
                val gamma = 1f - regions.faceLift[k] * (1f - d)
                r = Math.pow(r.coerceIn(0f, 1f).toDouble(), gamma.toDouble()).toFloat()
                g = Math.pow(g.coerceIn(0f, 1f).toDouble(), gamma.toDouble()).toFloat()
                b = Math.pow(b.coerceIn(0f, 1f).toDouble(), gamma.toDouble()).toFloat()
            }
            if (regions.glare > 0f && regions.base != null) {
                // Блик: очень яркая точка на заметно более тёмном окружении.
                val y = 0.213f * r + 0.715f * g + 0.072f * b
                val excess = y - regions.base.sample(u, v)
                if (y > 0.82f && excess > 0.15f) {
                    val gain = 1f - regions.glare * 0.25f * ((y - 0.82f) / 0.18f).coerceIn(0f, 1f) *
                        ((excess - 0.15f) / 0.2f).coerceIn(0f, 1f)
                    r *= gain
                    g *= gain
                    b *= gain
                }
            }
            val person = regions.person
            val back = regions.background
            if (person != null && back != null) {
                val m = person.sample(u, v)
                // Мягкая граница по маске.
                val keep = ((m - 0.25f) / 0.5f).coerceIn(0f, 1f)
                r = back.r.sample(u, v) * (1 - keep) + r * keep
                g = back.g.sample(u, v) * (1 - keep) + g * keep
                b = back.b.sample(u, v) * (1 - keep) + b * keep
            }
            px[i] = rgb(r * 255f, g * 255f, b * 255f)
        }
    }
}

fun isIdle(regions: Regions) = regions.sky == null && regions.vegetation == null && regions.faces.isEmpty() &&
    abs(regions.glare) < 0.01f && regions.background == null
