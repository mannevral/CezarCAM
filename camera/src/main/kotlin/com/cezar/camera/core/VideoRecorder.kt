package com.cezar.camera.core

import android.content.ContentValues
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** MediaRecorder с записью сразу в MediaStore. Вызывается из потока камеры. */
class VideoRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var started = false

    /** Не null, пока запись подготовлена или идёт. */
    var surface: Surface? = null
        private set

    fun prepare(option: VideoOption, orientation: Int, audio: Boolean): Surface {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "CEZAR_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/CEZAR")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val target = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore не создал файл")
        uri = target
        val descriptor = context.contentResolver.openFileDescriptor(target, "rw")!!
        file = descriptor
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        recorder = r
        if (audio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setOutputFile(descriptor.fileDescriptor)
        r.setVideoSize(option.width, option.height)
        r.setVideoFrameRate(option.fps)
        // H.264 не тянет 8K, а HEVC при том же качестве меньше весит.
        val hevc = option.width >= 7680
        val bits = option.width.toLong() * option.height * option.fps * (if (hevc) 10 else 15) / 100
        r.setVideoEncodingBitRate(bits.coerceAtMost(120_000_000L).toInt())
        r.setVideoEncoder(if (hevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
        if (audio) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(192_000)
            r.setAudioSamplingRate(48_000)
        }
        r.setOrientationHint(orientation)
        r.prepare()
        return r.surface.also { surface = it }
    }

    fun start() {
        recorder!!.start()
        started = true
    }

    /** Завершает запись. Возвращает false, если сохранять нечего. */
    fun finish(): Boolean {
        val saved = started && runCatching { recorder?.stop() }.isSuccess
        recorder?.release()
        recorder = null
        surface = null
        started = false
        runCatching { file?.close() }
        file = null
        uri?.let {
            if (saved) {
                context.contentResolver.update(it, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            } else {
                context.contentResolver.delete(it, null, null)
            }
        }
        uri = null
        return saved
    }
}
