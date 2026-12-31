package com.cezar.camera.core

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.*
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ExifInterface
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Camera2 state is confined to [handler]. File I/O is performed on [ioExecutor]. */
class CameraController(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onSaved: (Uri, String) -> Unit,
) {
    val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val store = PhotoStore(context)
    private val thread = HandlerThread("cezar-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val mainHandler = Handler(context.mainLooper)
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cezar-photo-writer").apply { priority = Thread.NORM_PRIORITY }
    }

    private var generation = 0
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var preview: Surface? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var lens: Lens? = null
    private var settings = ShotSettings()

    private class Shot(val wantRaw: Boolean, val orientation: Int) {
        val name = "CEZAR_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        var jpeg: ByteArray? = null
        var raw: Image? = null
        var result: TotalCaptureResult? = null
    }

    private var shot: Shot? = null

    private fun status(message: String) = mainHandler.post { onStatus(message) }
    private fun saved(uri: Uri, info: String) = mainHandler.post { onSaved(uri, info) }

    @SuppressLint("MissingPermission")
    fun open(newLens: Lens, surface: Surface) = handler.post {
        closeNow()
        val gen = generation
        lens = newLens
        preview = surface
        try {
            manager.openCamera(newLens.openId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (gen != generation) return camera.close()
                    device = camera
                    createSession(gen, withRaw = settings.saveRaw && newLens.rawSize != null)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (gen == generation) {
                        device = null
                        session?.close()
                        session = null
                        status("Камера отключена")
                    }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (gen == generation) {
                        device = null
                        status("Ошибка камеры: $error")
                    }
                }
            }, handler)
        } catch (e: Exception) {
            status("Камера не открылась: ${e.message}")
        }
    }

    private fun createSession(gen: Int, withRaw: Boolean) {
        val camera = device ?: return
        val l = lens ?: return
        session?.close()
        session = null
        jpegReader?.close()
        rawReader?.close()

        val jpeg = ImageReader.newInstance(l.jpegSize.width, l.jpegSize.height, ImageFormat.JPEG, 2)
        jpeg.setOnImageAvailableListener({ reader ->
            val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
            image.use {
                val buffer = it.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                shot?.jpeg = bytes
            }
            finishIfReady()
        }, handler)
        jpegReader = jpeg

        rawReader = if (withRaw) l.rawSize?.let { size ->
            ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 2).apply {
                setOnImageAvailableListener({ reader ->
                    val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                    val current = shot
                    if (current?.wantRaw == true && current.raw == null) current.raw = image
                    else image.close()
                    finishIfReady()
                }, handler)
            }
        } else null

        val outputs = listOfNotNull(preview, jpeg.surface, rawReader?.surface).map { surface ->
            OutputConfiguration(surface).apply { l.physicalId?.let { setPhysicalCameraId(it) } }
        }
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (gen != generation) {
                    s.close()
                    return
                }
                session = s
                applyPreview()
                status(if (rawReader != null) "Готово · RAW включён" else if (l.rawSize != null) "Готово · JPEG (RAW выключен)" else "Готово · JPEG")
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                s.close()
                if (gen != generation) return
                if (withRaw) {
                    status("RAW-сессия не поддерживается, переключаюсь на JPEG")
                    createSession(gen, withRaw = false)
                } else status("Не удалось настроить потоки камеры")
            }
        }
        try {
            camera.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outputs,
                    { runnable -> handler.post(runnable) },
                    callback,
                )
            )
        } catch (e: Exception) {
            if (withRaw) createSession(gen, withRaw = false)
            else status("Сессия не создана: ${e.message}")
        }
    }

    fun update(value: ShotSettings) = handler.post {
        val previousRaw = settings.saveRaw && lens?.rawSize != null
        settings = value
        val requestedRaw = settings.saveRaw && lens?.rawSize != null
        if (previousRaw != requestedRaw && device != null && preview?.isValid == true && shot == null) {
            createSession(generation, withRaw = requestedRaw)
        } else {
            applyPreview()
        }
    }

    private fun CaptureRequest.Builder.apply(l: Lens, forPreview: Boolean) {
        val s = settings
        set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

        val isoRange = l.isoRange
        val expRange = l.exposureRange
        if (s.manualExposure && isoRange != null && expRange != null) {
            set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.SENSOR_SENSITIVITY, isoRange.clamp(s.iso ?: 100))
            var exposure = expRange.clamp(s.exposureNs ?: 10_000_000L)
            // Avoid making the live view unusably slow at very long manual exposures.
            if (forPreview) exposure = minOf(exposure, 100_000_000L)
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure)
        } else {
            set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            l.evRange?.let { set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, it.clamp(s.ev)) }
        }

        if (s.focusDiopters != null && l.minFocusDistance > 0f) {
            set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            set(CaptureRequest.LENS_FOCUS_DISTANCE, s.focusDiopters.coerceIn(0f, l.minFocusDistance))
        } else if (l.continuousAf) {
            set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        if (s.awbMode in l.awbModes) set(CaptureRequest.CONTROL_AWB_MODE, s.awbMode)
        if (l.hasFlash && s.torch) set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
        else set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)

        applyZoom(l, s.zoom)
    }

    private fun CaptureRequest.Builder.applyZoom(l: Lens, zoom: Float) {
        val ratio = if (Build.VERSION.SDK_INT >= 30 && l.physicalId == null)
            l.chars[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE] else null
        if (ratio != null) {
            set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio.clamp(zoom))
        } else {
            val active = l.chars[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return
            val max = l.chars[CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM] ?: 1f
            val z = zoom.coerceIn(1f, max)
            val width = (active.width() / z).toInt().coerceAtLeast(1)
            val height = (active.height() / z).toInt().coerceAtLeast(1)
            val left = active.left + (active.width() - width) / 2
            val top = active.top + (active.height() - height) / 2
            set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + width, top + height))
        }
    }

    private fun applyPreview() {
        val camera = device ?: return
        val activeSession = session ?: return
        val l = lens ?: return
        val surface = preview ?: return
        if (!surface.isValid) return
        try {
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                apply(l, forPreview = true)
            }
            activeSession.setRepeatingRequest(request.build(), null, handler)
        } catch (e: Exception) {
            status("Превью: ${e.message}")
        }
    }

    /** [deviceDegrees] is the clockwise device orientation, rounded to 90 degrees. */
    fun capture(deviceDegrees: Int) = handler.post {
        val camera = device ?: return@post
        val activeSession = session ?: return@post
        val l = lens ?: return@post
        if (shot != null) return@post
        // Camera2 JPEG orientation is sensor orientation minus device rotation for back cameras.
        // Front cameras use the opposite direction because their sensor is mirrored.
        val sign = if (l.isFront) 1 else -1
        val orientation = (l.sensorOrientation + sign * deviceDegrees + 360) % 360
        val current = Shot(settings.saveRaw && rawReader != null, orientation)
        shot = current
        status("Съёмка…")
        try {
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(jpegReader!!.surface)
                if (current.wantRaw) addTarget(rawReader!!.surface)
                apply(l, forPreview = false)
                set(CaptureRequest.JPEG_ORIENTATION, orientation)
                set(CaptureRequest.JPEG_QUALITY, 97.toByte())
                if (l.hasFlash && !settings.torch && !settings.manualExposure) {
                    set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH)
                }
            }
            activeSession.capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    current.result = result
                    finishIfReady()
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure,
                ) = fail("Снимок не получен")
            }, handler)
        } catch (e: Exception) {
            fail("Съёмка: ${e.message}")
        }
    }

    private fun fail(message: String) {
        shot?.raw?.close()
        shot = null
        status(message)
    }

    private fun finishIfReady() {
        val current = shot ?: return
        val l = lens ?: return
        val jpeg = current.jpeg ?: return
        val result = current.result ?: return
        if (current.wantRaw && current.raw == null) return
        shot = null
        val rawImage = current.raw
        try {
            ioExecutor.execute {
                try {
                    val uri = store.save("${current.name}.jpg", "image/jpeg") { it.write(jpeg) }
                    var info = describe(result)
                    if (rawImage != null) {
                        rawImage.use { raw ->
                            try {
                                @Suppress("DEPRECATION")
                                val metadata: CaptureResult =
                                    l.physicalId?.let { result.physicalCameraResults[it] } ?: result
                                DngCreator(l.chars, metadata).use { dng ->
                                    dng.setOrientation(exifOrientation(current.orientation))
                                    store.save("${current.name}.dng", "image/x-adobe-dng") {
                                        dng.writeImage(it, raw)
                                    }
                                }
                                info += " · DNG"
                            } catch (e: Exception) {
                                info += " · DNG не сохранён: ${e.message}"
                            }
                        }
                    }
                    saved(uri, info)
                } catch (e: Exception) {
                    rawImage?.close()
                    status("Не сохранено: ${e.message}")
                }
            }
        } catch (e: Exception) {
            rawImage?.close()
            status("Не удалось запустить сохранение: ${e.message}")
        }
    }

    private fun exifOrientation(degrees: Int) = when (degrees) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    private fun describe(result: CaptureResult) = listOfNotNull(
        result[CaptureResult.SENSOR_SENSITIVITY]?.let { "ISO $it" },
        result[CaptureResult.SENSOR_EXPOSURE_TIME]?.let { formatExposure(it) },
        result[CaptureResult.LENS_APERTURE]?.let { "f/$it" },
        result[CaptureResult.LENS_FOCAL_LENGTH]?.let { "%.1f мм".format(it) },
    ).joinToString(" · ")

    fun close() = handler.post { closeNow() }

    fun release() {
        close()
        ioExecutor.shutdown()
        thread.quitSafely()
    }

    private fun closeNow() {
        generation++
        shot?.raw?.close()
        shot = null
        session?.close()
        session = null
        device?.close()
        device = null
        jpegReader?.close()
        jpegReader = null
        rawReader?.close()
        rawReader = null
        preview?.release()
        preview = null
    }
}

fun formatExposure(ns: Long): String =
    if (ns >= 300_000_000L) "%.1f с".format(ns / 1e9) else "1/${(1e9 / ns).toLong().coerceAtLeast(1)}"
