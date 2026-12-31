package com.cezar.camera.controls

import android.hardware.camera2.CameraMetadata
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import com.cezar.camera.core.Lens
import com.cezar.camera.core.ShotSettings
import com.cezar.camera.core.formatExposure
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/** Показывает только то, что объектив поддерживает по CameraCharacteristics. */
@Composable
fun ProPanel(lens: Lens, settings: ShotSettings, onChange: (ShotSettings) -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(max = 260.dp)
            .background(Color(0xFF17151D), MaterialTheme.shapes.large)
            .verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        val iso = lens.isoRange
        val exposure = lens.exposureRange
        if (iso != null && exposure != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Ручная экспозиция", Modifier.weight(1f), color = Color.White)
                Switch(settings.manualExposure, onCheckedChange = { on ->
                    onChange(
                        settings.copy(
                            iso = if (on) iso.clamp(100) else null,
                            exposureNs = if (on) exposure.clamp(10_000_000L) else null,
                        )
                    )
                })
            }
            settings.iso?.let { value ->
                LogSlider("ISO $value", value.toDouble(), iso.lower.toDouble(), iso.upper.toDouble()) {
                    onChange(settings.copy(iso = it.roundToInt()))
                }
            }
            settings.exposureNs?.let { value ->
                LogSlider(
                    "Выдержка ${formatExposure(value)}", value.toDouble(),
                    exposure.lower.toDouble(), exposure.upper.toDouble(),
                ) { onChange(settings.copy(exposureNs = it.toLong())) }
            }
        }
        val ev = lens.evRange
        if (ev != null && !settings.manualExposure) {
            Text("Экспокоррекция  %+.1f EV".format(settings.ev * lens.evStep), color = Color.White)
            Slider(
                value = settings.ev.toFloat(),
                onValueChange = { onChange(settings.copy(ev = it.roundToInt())) },
                valueRange = ev.lower.toFloat()..ev.upper.toFloat(),
            )
        }
        if (lens.minFocusDistance > 0f) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Ручной фокус", Modifier.weight(1f))
                Switch(settings.focusDiopters != null, onCheckedChange = {
                    onChange(settings.copy(focusDiopters = if (it) 0f else null))
                })
            }
            settings.focusDiopters?.let { d ->
                Text(if (d == 0f) "Фокус: ∞" else "Фокус: ≈ %.2f м".format(1f / d), color = Color.White)
                Slider(
                    value = d,
                    onValueChange = { onChange(settings.copy(focusDiopters = it)) },
                    valueRange = 0f..lens.minFocusDistance,
                )
            }
        }
        Text("Баланс белого", color = Color.White)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            lens.awbModes.forEach { mode ->
                val name = awbName(mode) ?: return@forEach
                FilterChip(
                    selected = settings.awbMode == mode,
                    onClick = { onChange(settings.copy(awbMode = mode)) },
                    label = { Text(name) },
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
        if (lens.rawSize != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("RAW (DNG) вместе с JPEG", Modifier.weight(1f), color = Color.White)
                Switch(settings.saveRaw, onCheckedChange = { onChange(settings.copy(saveRaw = it)) })
            }
        }
    }
}

@Composable
private fun LogSlider(title: String, value: Double, min: Double, max: Double, set: (Double) -> Unit) {
    val span = ln(max / min)
    Text(title, color = Color.White)
    Slider(
        value = (ln(value / min) / span).toFloat().coerceIn(0f, 1f),
        onValueChange = { set(min * exp(it * span)) },
    )
}

private fun awbName(mode: Int) = when (mode) {
    CameraMetadata.CONTROL_AWB_MODE_AUTO -> "Авто"
    CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT -> "Лампа"
    CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT -> "Люминесцент"
    CameraMetadata.CONTROL_AWB_MODE_WARM_FLUORESCENT -> "Тёплый люм."
    CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT -> "Солнце"
    CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT -> "Облачно"
    CameraMetadata.CONTROL_AWB_MODE_TWILIGHT -> "Сумерки"
    CameraMetadata.CONTROL_AWB_MODE_SHADE -> "Тень"
    else -> null
}
