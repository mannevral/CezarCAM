package com.cezar.camera.core

import android.net.Uri

enum class CaptureMode(val title: String) { PHOTO("Фото"), HDR("HDR"), NIGHT("Ночь"), PORTRAIT("Портрет"), VIDEO("Видео") }

data class VideoOption(val width: Int, val height: Int, val fps: Int) {
    val title get() = if (width >= 7680) "8K$fps" else "${height}p$fps"
}

/** [jpegs][0] — эталонный кадр, уже сохранённый как [original]; [ratios] — экспозиция относительно него. */
class Captured(
    val name: String,
    val original: Uri,
    val jpegs: List<ByteArray>,
    val ratios: List<Float>,
    val mode: CaptureMode,
    /** Во сколько раз кадры вырезаны программным зумом. */
    val digital: Float = 1f,
)
