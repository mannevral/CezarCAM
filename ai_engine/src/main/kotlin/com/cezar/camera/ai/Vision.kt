package com.cezar.camera.ai

import ai.onnxruntime.OnnxTensor
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import com.cezar.camera.pipeline.Face
import com.cezar.camera.pipeline.Gray
import com.cezar.camera.pipeline.YuNet
import java.nio.FloatBuffer

/**
 * Поиск людей и лиц. Модели маленькие и работают на CPU.
 * [rotation] поворачивает кадр сенсора в вертикальное положение: на боку модели ошибаются.
 */
class Vision(private val context: Context) {
    private fun upright(source: Bitmap, rotation: Int): Bitmap =
        if (rotation == 0) source
        else Bitmap.createBitmap(source, 0, 0, source.width, source.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)

    /** Маска людей в координатах исходного (не повёрнутого) кадра. */
    fun person(source: Bitmap, rotation: Int): Gray {
        val side = 192
        val small = Bitmap.createScaledBitmap(upright(source, rotation), side, side, true)
        val px = IntArray(side * side)
        small.getPixels(px, 0, side, 0, 0, side, side)
        val input = FloatArray(3 * side * side)
        for (i in px.indices) for (c in 0..2) {
            input[c * side * side + i] = ((px[i] shr (16 - 8 * c)) and 255) / 127.5f - 1f
        }
        val out = run("pphumanseg.onnx", input, side).values.first()
        val mask = Gray(side, side, FloatArray(side * side) {
            val back = out[it]
            val front = out[side * side + it]
            // Выход модели — вероятности; если это логиты, считаем softmax.
            if (back >= 0f && front >= 0f && back + front in 0.98f..1.02f) front
            else (1.0 / (1.0 + kotlin.math.exp((back - front).toDouble()))).toFloat()
        })
        return unrotate(mask, rotation)
    }

    /** Лица в долях исходного кадра. */
    fun faces(source: Bitmap, rotation: Int): List<Face> {
        val side = 640
        val turned = upright(source, rotation)
        val scale = side.toFloat() / maxOf(turned.width, turned.height)
        val w = (turned.width * scale).toInt()
        val h = (turned.height * scale).toInt()
        val small = Bitmap.createScaledBitmap(turned, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        val input = FloatArray(3 * side * side)
        // YuNet ждёт BGR 0..255; свободная часть квадрата остаётся чёрной.
        for (y in 0 until h) for (x in 0 until w) for (c in 0..2) {
            input[c * side * side + y * side + x] = ((px[y * w + x] shr (8 * c)) and 255).toFloat()
        }
        return YuNet.decode(run("yunet.onnx", input, side), side).map {
            val x0 = it.x / w
            val y0 = it.y / h
            val fw = it.w / w
            val fh = it.h / h
            when (rotation) {
                90 -> Face(y0, 1 - x0 - fw, fh, fw, it.score)
                180 -> Face(1 - x0 - fw, 1 - y0 - fh, fw, fh, it.score)
                270 -> Face(1 - y0 - fh, x0, fh, fw, it.score)
                else -> Face(x0, y0, fw, fh, it.score)
            }
        }
    }

    private fun unrotate(mask: Gray, rotation: Int): Gray {
        if (rotation == 0) return mask
        val n = mask.width
        return Gray(n, n, FloatArray(n * n) {
            val x = it % n
            val y = it / n
            when (rotation) {
                90 -> mask[n - 1 - y, x]
                180 -> mask[n - 1 - x, n - 1 - y]
                else -> mask[y, n - 1 - x]
            }
        })
    }

    private fun run(file: String, data: FloatArray, side: Int): Map<String, FloatArray> {
        val (session, _) = Sessions.open(context, file, Accelerator.CPU, 0, emptyMap())
        session.use {
            val shape = longArrayOf(1, 3, side.toLong(), side.toLong())
            OnnxTensor.createTensor(Sessions.env, FloatBuffer.wrap(data), shape).use { tensor ->
                session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                    return result.associate { entry ->
                        val buffer = (entry.value as OnnxTensor).floatBuffer
                        entry.key to FloatArray(buffer.remaining()).also { buffer.get(it) }
                    }
                }
            }
        }
    }
}
