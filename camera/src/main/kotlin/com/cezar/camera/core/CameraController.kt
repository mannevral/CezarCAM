package com.cezar.camera.core

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.*
import android.hardware.camera2.params.MeteringRectangle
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
    /** Оригинал сохранён; кадры переданы на обработку. */
    private val onCaptured: (Captured) -> Unit,
) {
    /** В UI-потоке: навёлся ли фокус после касания; null — возврат к непрерывному фокусу. */
    var onFocus: (Boolean?) -> Unit = {}
    /** В UI-потоке: объектив не настраивается (бывает у отдельных физических сенсоров). */
    var onLensFailed: (Lens) -> Unit = {}
    private var active = true
    private var opening = false
    private var retries = 0
    /** Вызывается в UI-потоке при старте и остановке записи. */
    var onRecording: (Boolean) -> Unit = {}
    private val video = VideoRecorder(context.applicationContext)
    private var recordFps = 30

    private val cacheDir = context.cacheDir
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

    private class Shot(
        val wantRaw: Boolean,
        val orientation: Int,
        val mode: CaptureMode,
        val count: Int,
        val digital: Float,
        val pickSharpest: Boolean,
    ) {
        val name = "CEZAR_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        /** JPEG и метаданные сопоставляются по времени сенсора. */
        val jpegs = sortedMapOf<Long, ByteArray>()
        val results = sortedMapOf<Long, TotalCaptureResult>()
        var raw: Image? = null
        var reference = 0
    }

    private var lastPreview: TotalCaptureResult? = null
    private var focusPoint: Pair<Float, Float>? = null
    private var focusReported = false
    private var focusSerial = 0

    private var shot: Shot? = null

    private fun status(message: String) = mainHandler.post { onStatus(message) }
    private fun saved(uri: Uri, info: String) = mainHandler.post { onSaved(uri, info) }

    fun open(newLens: Lens, surface: Surface) = handler.post {
        closeNow()
        lens = newLens
        preview = surface
        retries = 0
        openDevice()
    }

    /** Приложение свёрнуто: отдаём камеру системе, иначе она отберёт её с ошибкой. */
    fun pause() = handler.post {
        active = false
        closeDevice()
    }

    fun resume() = handler.post {
        active = true
        retries = 0
        if (device == null && !opening) openDevice()
    }

    @SuppressLint("MissingPermission")
    private fun openDevice() {
        val newLens = lens ?: return
        if (!active || preview?.isValid != true) return
        val gen = generation
        opening = true
        lastPreview = null
        focusPoint = null
        try {
            manager.openCamera(newLens.openId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (gen != generation) return camera.close()
                    opening = false
                    device = camera
                    createSession(gen, withRaw = settings.saveRaw && newLens.rawSize != null)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (gen == generation) retry("Камера отключена")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (gen == generation) retry("Ошибка камеры: $error")
                }
            }, handler)
        } catch (e: Exception) {
            retry("Камера не открылась: ${e.message}")
        }
    }

    /** Камера часто занята лишь мгновение (сворачивание, звонок), поэтому открываем снова. */
    private fun retry(message: String) {
        closeDevice()
        if (!active) return
        if (retries >= 5) {
            status(message)
            return
        }
        retries++
        status("Камера занята, пробую снова…")
        val gen = generation
        handler.postDelayed({ if (gen == generation && device == null && !opening) openDevice() }, 400L * retries)
    }

    private fun createSession(gen: Int, withRaw: Boolean) {
        val camera = device ?: return
        val l = lens ?: return
        session?.close()
        session = null
        jpegReader?.close()
        rawReader?.close()

        val jpeg = ImageReader.newInstance(l.jpegSize.width, l.jpegSize.height, ImageFormat.JPEG, 4)
        jpeg.setOnImageAvailableListener({ reader ->
            val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
            image.use {
                val buffer = it.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                shot?.jpegs?.put(it.timestamp, bytes)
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
                retries = 0
                applyPreview()
                status(if (rawReader != null) "Готово · RAW включён" else if (l.rawSize != null) "Готово · JPEG (RAW выключен)" else "Готово · JPEG")
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                s.close()
                if (gen != generation) return
                if (withRaw) {
                    status("RAW-сессия не поддерживается, переключаюсь на JPEG")
                    createSession(gen, withRaw = false)
                } else {
                    status("Не удалось настроить потоки камеры")
                    mainHandler.post { onLensFailed(l) }
                }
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
            else {
                status("Сессия не создана: ${e.message}")
                mainHandler.post { onLensFailed(l) }
            }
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
        } else if (focusPoint != null) {
            set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            meteringRect(l, focusPoint!!.first, focusPoint!!.second)?.let {
                set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(it))
                if ((l.chars[CameraCharacteristics.CONTROL_MAX_REGIONS_AE] ?: 0) > 0) {
                    set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(it))
                }
            }
        } else if (l.continuousAf) {
            set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        if (s.awbMode in l.awbModes) set(CaptureRequest.CONTROL_AWB_MODE, s.awbMode)
        if (l.hasFlash && s.torch) set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
        else set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)

        applyZoom(l, s.zoom)
    }

    /** Аппаратные коррекции процессора камеры для фотографии. */
    private fun CaptureRequest.Builder.applyQuality(l: Lens) {
        fun best(key: CameraCharacteristics.Key<IntArray>, target: CaptureRequest.Key<Int>, value: Int) {
            if (l.chars[key]?.contains(value) == true) set(target, value)
        }
        best(
            CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
            CaptureRequest.EDGE_MODE,
            CameraMetadata.EDGE_MODE_HIGH_QUALITY,
        )
        best(
            CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES,
            CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
            CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY,
        )
        best(
            CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES,
            CaptureRequest.DISTORTION_CORRECTION_MODE,
            CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY,
        )
        best(
            CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
            CaptureRequest.NOISE_REDUCTION_MODE,
            CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY,
        )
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

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
            lastPreview = result
            if (focusPoint == null || focusReported) return
            val state = result[CaptureResult.CONTROL_AF_STATE] ?: return
            if (state == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                state == CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
            ) {
                focusReported = true
                val ok = state == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED
                mainHandler.post { onFocus(ok) }
            }
        }
    }

    /** Точка в координатах видоискателя 0..1 (экран вертикальный). */
    fun focusAt(x: Float, y: Float) = handler.post {
        val l = lens ?: return@post
        val camera = device ?: return@post
        val active = session ?: return@post
        val surface = preview ?: return@post
        if (shot != null) return@post
        if ((l.chars[CameraCharacteristics.CONTROL_MAX_REGIONS_AF] ?: 0) < 1) {
            status("У этой камеры фиксированный фокус")
            return@post
        }
        focusPoint = x to y
        focusReported = false
        scheduleFocusRelease()
        try {
            val trigger = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                apply(l, forPreview = true)
            }
            // Сначала сбросить прежнюю блокировку, затем запустить наведение на новую точку.
            trigger.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            active.capture(trigger.build(), null, handler)
            applyPreview()
            trigger.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            active.capture(trigger.build(), null, handler)
        } catch (e: Exception) {
            status("Фокус: ${e.message}")
        }
    }

    /** Пока пользователь меняет яркость, точка фокуса не отпускается. */
    fun holdFocus() = handler.post { if (focusPoint != null) scheduleFocusRelease() }

    private fun scheduleFocusRelease() {
        val serial = ++focusSerial
        handler.postDelayed({
            if (serial == focusSerial && shot == null) {
                focusPoint = null
                applyPreview()
                mainHandler.post { onFocus(null) }
            }
        }, 6000)
    }

    private fun meteringRect(l: Lens, x: Float, y: Float): MeteringRectangle? {
        val array = l.chars[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return null
        val vx = if (l.isFront) 1f - x else x
        val (u, v) = when (l.sensorOrientation) {
            90 -> y to 1f - vx
            270 -> 1f - y to vx
            180 -> 1f - vx to 1f - y
            else -> vx to y
        }
        val half = array.width() / 20
        val cx = (u * array.width()).toInt().coerceIn(half, array.width() - half)
        val cy = (v * array.height()).toInt().coerceIn(half, array.height() - half)
        return MeteringRectangle(cx - half, cy - half, half * 2, half * 2, MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    fun startVideo(option: VideoOption, deviceDegrees: Int, audio: Boolean) = handler.post {
        val camera = device ?: return@post
        val l = lens ?: return@post
        val view = preview ?: return@post
        if (video.surface != null || shot != null) return@post
        val sign = if (l.isFront) -1 else 1
        try {
            val surface = video.prepare(option, (l.sensorOrientation + sign * deviceDegrees + 360) % 360, audio)
            recordFps = option.fps
            session?.close()
            session = null
            val gen = generation
            val outputs = listOf(view, surface).map { s ->
                OutputConfiguration(s).apply { l.physicalId?.let { setPhysicalCameraId(it) } }
            }
            camera.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR, outputs, { handler.post(it) },
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            if (gen != generation) return
                            session = s
                            try {
                                applyPreview()
                                video.start()
                                mainHandler.post { onRecording(true) }
                                status("Идёт запись")
                            } catch (e: Exception) {
                                abortVideo("Запись не началась: ${e.message}")
                            }
                        }

                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            if (gen == generation) abortVideo("Камера не поддерживает ${option.title}")
                        }
                    },
                )
            )
        } catch (e: Exception) {
            abortVideo("Видео: ${e.message}")
        }
    }

    private fun abortVideo(message: String) {
        video.finish()
        mainHandler.post { onRecording(false) }
        status(message)
        createSession(generation, withRaw = lens?.rawSize != null)
    }

    fun stopVideo() = handler.post {
        if (video.surface == null) return@post
        runCatching { session?.stopRepeating() }
        session?.close()
        session = null
        val saved = video.finish()
        mainHandler.post { onRecording(false) }
        status(if (saved) "Видео сохранено в DCIM/CEZAR" else "Запись слишком короткая, файл удалён")
        createSession(generation, withRaw = lens?.rawSize != null)
    }

    private fun dropVideo() {
        if (video.surface == null) return
        video.finish()
        mainHandler.post { onRecording(false) }
    }

    private fun applyPreview() {
        val camera = device ?: return
        val activeSession = session ?: return
        val l = lens ?: return
        val surface = preview ?: return
        if (!surface.isValid) return
        try {
            val request = camera.createCaptureRequest(
                if (video.surface != null) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
            ).apply {
                addTarget(surface)
                video.surface?.let {
                    addTarget(it)
                    set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, android.util.Range(recordFps, recordFps))
                    if (l.chars[CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES]
                            ?.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true
                    ) set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)
                }
                apply(l, forPreview = true)
            }
            activeSession.setRepeatingRequest(request.build(), previewCallback, handler)
        } catch (e: Exception) {
            status("Превью: ${e.message}")
        }
    }

    /** [deviceDegrees]: поворот телефона по часовой стрелке, кратный 90. */
    fun capture(deviceDegrees: Int, mode: CaptureMode, frames: Int, bestShot: Boolean = false) = handler.post {
        val camera = device ?: return@post
        val activeSession = session ?: return@post
        val l = lens ?: return@post
        if (shot != null) return@post
        // Задняя камера: сенсор + поворот телефона; фронтальная: сенсор - поворот.
        val sign = if (l.isFront) -1 else 1
        val orientation = (l.sensorOrientation + sign * deviceDegrees + 360) % 360

        val base = lastPreview
        val baseIso = base?.get(CaptureResult.SENSOR_SENSITIVITY)
        val baseTime = base?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        val canBracket = l.isoRange != null && l.exposureRange != null &&
            baseIso != null && baseTime != null && !settings.manualExposure
        // Эталон (0 EV) всегда первый. Без ручного сенсора HDR превращается в стек одной экспозиции.
        val factors: List<Float> = when {
            mode == CaptureMode.HDR && canBracket -> listOf(1f, 0.25f, 4f)
            mode == CaptureMode.HDR -> List(3) { 1f }
            // Три кадра на выбор; с RAW и длинной ручной выдержкой снимаем один.
            mode == CaptureMode.PHOTO && bestShot && !settings.saveRaw &&
                (settings.exposureNs ?: 0L) < 100_000_000L -> List(3) { 1f }
            else -> List(frames.coerceIn(1, 8)) { 1f }
        }
        val pickSharpest = mode == CaptureMode.PHOTO && factors.size > 1
        val wantRaw = settings.saveRaw && rawReader != null && factors.size == 1
        val current = Shot(wantRaw, orientation, mode, factors.size, settings.digital, pickSharpest)
        shot = current
        status(if (factors.size > 1) "Держите телефон неподвижно · ${factors.size} кадров" else "Съёмка…")
        try {
            val requests = factors.map { factor ->
                camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(jpegReader!!.surface)
                    if (current.wantRaw) addTarget(rawReader!!.surface)
                    apply(l, forPreview = false)
                    applyQuality(l)
                    set(CaptureRequest.JPEG_ORIENTATION, orientation)
                    set(CaptureRequest.JPEG_QUALITY, 97.toByte())
                    if (factors.size > 1) set(CaptureRequest.CONTROL_AWB_LOCK, true)
                    if (mode == CaptureMode.HDR && canBracket) {
                        var time = (baseTime!! * factor.toDouble()).toLong()
                        var iso = baseIso!!.toDouble()
                        // Длиннее 1/15 с не держим с рук: остаток добираем чувствительностью.
                        val limit = maxOf(66_000_000L, baseTime)
                        if (time > limit) {
                            iso *= time.toDouble() / limit
                            time = limit
                        }
                        set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, l.exposureRange!!.clamp(time))
                        set(CaptureRequest.SENSOR_SENSITIVITY, l.isoRange!!.clamp(iso.toInt()))
                    } else if (factors.size > 1) {
                        set(CaptureRequest.CONTROL_AE_LOCK, true)
                    }
                }.build()
            }
            val callback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    val time = result[CaptureResult.SENSOR_TIMESTAMP] ?: result.frameNumber
                    current.results[time] = result
                    finishIfReady()
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure,
                ) {
                    if (shot === current) fail("Снимок не получен")
                }
            }
            if (requests.size == 1) activeSession.capture(requests[0], callback, handler)
            else activeSession.captureBurst(requests, callback, handler)
            val exposure = settings.exposureNs ?: 0L
            handler.postDelayed({
                if (shot === current) fail("Камера не отдала кадры вовремя")
            }, 8000L + current.count * exposure / 1_000_000L)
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
        if (current.jpegs.size < current.count || current.results.size < current.count) return
        if (current.wantRaw && current.raw == null) return
        shot = null
        val results = current.results.values.toList()
        var jpegs = current.jpegs.values.toList()
        val result = results[0]
        fun exposureOf(r: CaptureResult) =
            (r[CaptureResult.SENSOR_EXPOSURE_TIME] ?: 1L).toDouble() * (r[CaptureResult.SENSOR_SENSITIVITY] ?: 100)
        var ratios = results.map { (exposureOf(it) / exposureOf(result)).toFloat() }
        val rawImage = current.raw
        try {
            ioExecutor.execute {
                try {
                    if (current.pickSharpest) {
                        jpegs = listOf(jpegs.maxBy { sharpness(it) })
                        ratios = listOf(1f)
                    }
                    if (current.digital > 1.01f) jpegs = jpegs.map { cropCenter(it, current.digital) }
                    val uri = store.save("${current.name}.jpg", "image/jpeg") { it.write(jpegs[0]) }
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
                    if (current.pickSharpest) info += " · лучший из ${current.count}"
                    if (jpegs.size > 1) info += " · кадров: ${jpegs.size}"
                    saved(uri, info)
                    mainHandler.post { onCaptured(Captured(current.name, uri, jpegs, ratios, current.mode, current.digital)) }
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

    /** Средняя сила перепадов яркости в центре уменьшенной копии: у смазанного кадра она меньше. */
    private fun sharpness(jpeg: ByteArray): Double {
        val options = BitmapFactory.Options().apply { inSampleSize = 4 }
        val image = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return 0.0
        val w = image.width
        val h = image.height
        val pixels = IntArray(w * h)
        image.getPixels(pixels, 0, w, 0, 0, w, h)
        image.recycle()
        fun green(i: Int) = (pixels[i] shr 8) and 255
        var sum = 0.0
        for (y in h / 6 until h * 5 / 6) for (x in w / 6 until w * 5 / 6) {
            val i = y * w + x
            val edge = 4 * green(i) - green(i - 1) - green(i + 1) - green(i - w) - green(i + w)
            sum += edge.toDouble() * edge
        }
        return sum
    }

    /** Вырезает центр кадра и сохраняет поворот и параметры съёмки. */
    private fun cropCenter(jpeg: ByteArray, factor: Float): ByteArray {
        val source = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
        val w = (source.width / factor).toInt()
        val h = (source.height / factor).toInt()
        val part = Bitmap.createBitmap(source, (source.width - w) / 2, (source.height - h) / 2, w, h)
        val file = java.io.File.createTempFile("zoom", ".jpg", cacheDir)
        try {
            file.outputStream().use { part.compress(Bitmap.CompressFormat.JPEG, 97, it) }
            val from = ExifInterface(java.io.ByteArrayInputStream(jpeg))
            val to = ExifInterface(file.path)
            listOf(
                ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_DATETIME, ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_ISO_SPEED_RATINGS, ExifInterface.TAG_FOCAL_LENGTH,
            ).forEach { tag -> from.getAttribute(tag)?.let { to.setAttribute(tag, it) } }
            to.saveAttributes()
            return file.readBytes()
        } finally {
            file.delete()
            part.recycle()
            source.recycle()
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
        closeDevice()
        preview?.release()
        preview = null
    }

    private fun closeDevice() {
        generation++
        opening = false
        shot?.raw?.close()
        shot = null
        dropVideo()
        session?.close()
        session = null
        device?.close()
        device = null
        jpegReader?.close()
        jpegReader = null
        rawReader?.close()
        rawReader = null
    }
}

fun formatExposure(ns: Long): String =
    if (ns >= 300_000_000L) "%.1f с".format(ns / 1e9) else "1/${(1e9 / ns).toLong().coerceAtLeast(1)}"
