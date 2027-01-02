package com.cezar.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Редактирование фото моделями Gemini по ключу пользователя. Оплата идёт с его аккаунта Google. */
object Gemini {
    private const val API = "https://generativelanguage.googleapis.com/v1/models/"

    val models = listOf(
        "gemini-nano-banana-2.1" to "Nano Banana 2.1",
        "gemini-3.1-flash-image" to "Nano Banana 2",
        "gemini-3-pro-image" to "Nano Banana Pro",
    )

    private const val TASK = "Enhance this photograph like a flagship smartphone camera pipeline: recover fine detail " +
        "and texture, remove noise, blur and compression artifacts, balance exposure and white balance. " +
        "Keep exactly the same scene, framing, objects, people, faces, text and composition. " +
        "Do not add, remove or restyle anything. Return only the photograph. "

    fun enhance(image: Bitmap, key: String, model: String, size: String, look: String): Bitmap {
        check(key.isNotBlank()) { "не задан API-ключ (Настройки → Online AI)" }
        val longest = maxOf(image.width, image.height)
        val scale = minOf(1f, 3072f / longest)
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(image, (image.width * scale).toInt(), (image.height * scale).toInt(), true)
        } else image
        val jpeg = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        val parts = JSONArray()
            .put(JSONObject().put("text", TASK + look))
            .put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", "image/jpeg")
                .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))))
        fun body(withSize: Boolean) = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")).apply {
                if (withSize) put("responseFormat", JSONObject().put("image", JSONObject().put("imageSize", size)))
            })
        var answer = request(API + model + ":generateContent", key, body(true))
        // Не все модели принимают выбор размера: тогда повторяем без него.
        if (answer.first == 400) answer = request(API + model + ":generateContent", key, body(false))
        if (answer.first != 200) error(explain(answer.first, answer.second))
        val content = JSONObject(answer.second).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
        val replies = content?.optJSONArray("parts") ?: error("сервер не вернул изображение")
        var data: String? = null
        for (i in 0 until replies.length()) {
            val part = replies.getJSONObject(i)
            if (part.optBoolean("thought")) continue
            val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data") ?: continue
            data = inline.getString("data")
        }
        val bytes = Base64.decode(data ?: error("сервер ответил без изображения"), Base64.DEFAULT)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("ответ не читается")
    }

    /** Проверка ключа без отправки фото. */
    fun check(key: String, model: String): String = runCatching {
        val (code, text) = request(API + model, key, null)
        if (code == 200) "Ключ принят, модель доступна. Платный доступ проверится на первом снимке."
        else explain(code, text)
    }.getOrElse { "Нет связи: ${it.message}" }

    private fun explain(code: Int, text: String): String {
        val message = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault("")
        return when (code) {
            429 -> "нет квоты: картиночные модели Gemini платные, включите оплату в Google AI Studio"
            401, 403 -> "ключ не принят: ${message.take(160)}"
            else -> "сервер ответил $code: ${message.take(160)}"
        }
    }

    private fun request(url: String, key: String, body: JSONObject?): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 180_000
            connection.setRequestProperty("x-goog-api-key", key.trim())
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = connection.responseCode
            val stream = if (code < 400) connection.inputStream else connection.errorStream
            return code to (stream?.use { it.readBytes().decodeToString() } ?: "")
        } finally {
            connection.disconnect()
        }
    }
}
