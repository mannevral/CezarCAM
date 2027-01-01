package com.cezar.camera.core

import android.hardware.camera2.CameraMetadata

/** null означает «авто». */
data class ShotSettings(
    val iso: Int? = null,
    val exposureNs: Long? = null,
    val ev: Int = 0,
    val focusDiopters: Float? = null,
    val awbMode: Int = CameraMetadata.CONTROL_AWB_MODE_AUTO,
    val zoom: Float = 1f,
    /** Программный зум поверх аппаратного: вырезка из центра кадра. */
    val digital: Float = 1f,
    val torch: Boolean = false,
    val saveRaw: Boolean = false,
) {
    val manualExposure get() = iso != null || exposureNs != null
}
