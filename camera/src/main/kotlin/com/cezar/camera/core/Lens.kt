package com.cezar.camera.core

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Range
import android.util.Size

/** One selectable logical camera or physical sensor exposed by a logical camera. */
data class Lens(
    val openId: String,
    val physicalId: String?,
    val chars: CameraCharacteristics,
    val label: String,
) {
    val isFront = chars[CameraCharacteristics.LENS_FACING] == CameraMetadata.LENS_FACING_FRONT
    val sensorOrientation = chars[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90

    private val capabilities =
        chars[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES] ?: intArrayOf()
    private val map = requireNotNull(chars[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP])

    val manualSensor =
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities
    val isoRange: Range<Int>? =
        if (manualSensor) chars[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE] else null
    val exposureRange: Range<Long>? =
        if (manualSensor) chars[CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE] else null

    val evRange: Range<Int>? = chars[CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE]
        ?.takeIf { it.lower != 0 || it.upper != 0 }
    val evStep: Float = chars[CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP]?.toFloat() ?: 0f

    /** Minimum focus distance in diopters; zero means manual focus is unavailable. */
    val minFocusDistance: Float =
        if (chars[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
                ?.contains(CameraMetadata.CONTROL_AF_MODE_OFF) == true
        ) chars[CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE] ?: 0f else 0f

    val continuousAf = chars[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
        ?.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true

    val awbModes: List<Int> =
        chars[CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES]?.toList() ?: emptyList()

    /** Фокусное расстояние в пересчёте на кадр 35 мм; 0, если камера его не сообщает. */
    val equivalentFocal: Float = run {
        val focal = chars[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull()
        val size = chars[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]
        if (focal == null || size == null) 0f
        else focal * 43.27f / kotlin.math.hypot(size.width, size.height)
    }

    fun sameAs(other: Lens) = openId == other.openId && physicalId == other.physicalId

    val hasFlash = chars[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true

    /** Zoom limits exposed by this camera. */
    val zoomRange: Range<Float> = if (Build.VERSION.SDK_INT >= 30 && physicalId == null) {
        chars[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE] ?: Range(1f, 1f)
    } else {
        Range(
            1f,
            (chars[CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM] ?: 1f)
                .coerceAtLeast(1f)
        )
    }

    /*
     * Keep the output-size arrays explicitly typed as Lists. Kotlin 2.x can otherwise
     * report ambiguous '+' overloads for Android platform Array<Size!> values.
     */
    private val jpegSizes: List<Size> = buildList {
        val regular: Array<Size>? = map.getOutputSizes(ImageFormat.JPEG)
        regular?.let { addAll(it.asList()) }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val highResolution: Array<Size>? = map.getHighResolutionOutputSizes(ImageFormat.JPEG)
            highResolution?.let { addAll(it.asList()) }
        }
    }

    val jpegSize: Size = jpegSizes
        .distinctBy { it.width to it.height }
        .maxByOrNull { it.width.toLong() * it.height }
        ?: error("JPEG output is unavailable")

    val rawSize: Size? =
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in capabilities) {
            val sizes: Array<Size>? = map.getOutputSizes(ImageFormat.RAW_SENSOR)
            sizes?.maxByOrNull { it.width.toLong() * it.height }
        } else {
            null
        }

    /** Preview size with the closest available aspect ratio to the JPEG output. */
    val previewSize: Size = run {
        val sizes: Array<Size>? = map.getOutputSizes(SurfaceTexture::class.java)
        val all: List<Size> = sizes?.asList() ?: emptyList()
        require(all.isNotEmpty()) { "Preview output is unavailable" }

        val bounded = all.filter { it.width <= 1920 && it.height <= 1440 }.ifEmpty { all }
        val ratio = jpegSize.width.toFloat() / jpegSize.height

        bounded
            .filter { size ->
                kotlin.math.abs(size.width.toFloat() / size.height.toFloat() - ratio) < 0.02f
            }
            .ifEmpty { bounded }
            .maxBy { it.width.toLong() * it.height }
    }

    /** 16:9-превью для видео, чтобы в кадре было то же, что в записи. */
    val videoPreviewSize: Size = map.getOutputSizes(SurfaceTexture::class.java)
        .filter { it.width <= 1920 && it.height <= 1080 && it.width * 9 == it.height * 16 }
        .maxByOrNull { it.width } ?: previewSize

    val videoOptions: List<VideoOption> = run {
        val sizes = map.getOutputSizes(android.media.MediaRecorder::class.java).orEmpty()
        val ranges = chars[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty()
        listOf(7680 to 4320, 3840 to 2160, 2560 to 1440, 1920 to 1080, 1280 to 720).flatMap { (w, h) ->
            val size = sizes.firstOrNull { it.width == w && it.height == h } ?: return@flatMap emptyList()
            val duration = map.getOutputMinFrameDuration(android.media.MediaRecorder::class.java, size)
            listOf(30, 60).filter { fps ->
                ranges.any { it.upper == fps } && (duration == 0L || duration <= 1_000_000_000L / fps + 100_000)
            }.map { VideoOption(w, h, it) }
        }
    }

    companion object {
        fun list(manager: CameraManager, physical: Boolean = false): List<Lens> =
            manager.cameraIdList.flatMap { id ->
                val chars = manager.getCameraCharacteristics(id)
                // Физические сенсоры показываются только по настройке: они дублируют
                // логическую камеру и отключают автоматическое переключение объективов.
                val sensors = if (physical) chars.physicalCameraIds.sorted().mapNotNull { pid ->
                    runCatching { make(id, pid, manager.getCameraCharacteristics(pid)) }.getOrNull()
                } else emptyList()
                listOfNotNull(make(id, null, chars)) + sensors
            }

        private fun make(
            id: String,
            physicalId: String?,
            characteristics: CameraCharacteristics,
        ): Lens? = runCatching {
            val facing = when (characteristics[CameraCharacteristics.LENS_FACING]) {
                CameraMetadata.LENS_FACING_FRONT -> "Фронт"
                CameraMetadata.LENS_FACING_BACK -> "Задняя"
                else -> "Внешняя"
            }
            val focal = characteristics[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]
                ?.firstOrNull()
            val focalLabel = focal?.let { " %.1f мм".format(it) } ?: ""
            val suffix = if (physicalId == null) " (авто)" else " #$physicalId"

            Lens(id, physicalId, characteristics, facing + focalLabel + suffix)
        }.getOrNull()
    }
}
