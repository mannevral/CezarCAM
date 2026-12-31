package com.cezar.camera.core

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.util.Range
import android.util.Size
import android.os.Build

/** Один объектив: либо камера целиком, либо физический сенсор внутри логической камеры. */
data class Lens(
    val openId: String,
    val physicalId: String?,
    val chars: CameraCharacteristics,
    val label: String,
) {
    val isFront = chars[CameraCharacteristics.LENS_FACING] == CameraMetadata.LENS_FACING_FRONT
    val sensorOrientation = chars[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90

    private val capabilities = chars[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES] ?: intArrayOf()
    private val map = chars[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]!!

    val manualSensor =
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities
    val isoRange: Range<Int>? =
        if (manualSensor) chars[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE] else null
    val exposureRange: Range<Long>? =
        if (manualSensor) chars[CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE] else null

    val evRange: Range<Int>? = chars[CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE]
        ?.takeIf { it.lower != 0 || it.upper != 0 }
    val evStep: Float = chars[CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP]?.toFloat() ?: 0f

    /** Максимум в диоптриях; 0, если ручного фокуса нет. */
    val minFocusDistance: Float =
        if (chars[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
                ?.contains(CameraMetadata.CONTROL_AF_MODE_OFF) == true
        ) chars[CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE] ?: 0f else 0f

    val continuousAf = chars[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
        ?.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true

    val awbModes: List<Int> =
        chars[CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES]?.toList() ?: emptyList()

    val hasFlash = chars[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true

    /** Zoom limits exposed by this camera. Digital crop is available on API 29 as well. */
    val zoomRange: Range<Float> = if (Build.VERSION.SDK_INT >= 30 && physicalId == null) {
        chars[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE] ?: Range(1f, 1f)
    } else {
        Range(1f, (chars[CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM] ?: 1f).coerceAtLeast(1f))
    }

    val jpegSize: Size = (
        map.getOutputSizes(ImageFormat.JPEG).orEmpty() +
            map.getHighResolutionOutputSizes(ImageFormat.JPEG).orEmpty()
        ).distinctBy { it.width to it.height }
        .maxByOrNull { it.width.toLong() * it.height }
        ?: error("JPEG output is unavailable")

    val rawSize: Size? =
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in capabilities)
            map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height }
        else null

    /** Превью с теми же пропорциями, что и снимок, не больше 1920 по длинной стороне. */
    val previewSize: Size = map.getOutputSizes(SurfaceTexture::class.java)
        .orEmpty()
        .let { all ->
            require(all.isNotEmpty()) { "Preview output is unavailable" }
            val bounded = all.filter { it.width <= 1920 && it.height <= 1440 }.ifEmpty { all }
            val ratio = jpegSize.width.toFloat() / jpegSize.height
            bounded.filter { kotlin.math.abs(it.width.toFloat() / it.height - ratio) < 0.02f }
                .ifEmpty { bounded }
                .maxBy { it.width.toLong() * it.height }
        }

    companion object {
        fun list(manager: CameraManager): List<Lens> = manager.cameraIdList.flatMap { id ->
            val chars = manager.getCameraCharacteristics(id)
            val main = make(id, null, chars)
            val physical = chars.physicalCameraIds.sorted().mapNotNull { pid ->
                runCatching { make(id, pid, manager.getCameraCharacteristics(pid)) }.getOrNull()
            }
            listOfNotNull(main) + physical.filterNotNull()
        }

        private fun make(id: String, pid: String?, c: CameraCharacteristics): Lens? = runCatching {
            val facing = when (c[CameraCharacteristics.LENS_FACING]) {
                CameraMetadata.LENS_FACING_FRONT -> "Фронт"
                CameraMetadata.LENS_FACING_BACK -> "Задняя"
                else -> "Внешняя"
            }
            val focal = c[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull()
            val mm = focal?.let { " %.1f мм".format(it) } ?: ""
            val suffix = if (pid == null) " (авто)" else " #$pid"
            Lens(id, pid, c, facing + mm + suffix)
        }.getOrNull()
    }
}
