package com.cezar.camera

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cezar.camera.ai.Accelerator
import com.cezar.camera.ai.Model
import com.cezar.camera.ai.Profile
import com.cezar.camera.ai.Recipe
import com.cezar.camera.ai.Style
import com.cezar.camera.pipeline.Filter
import com.cezar.camera.pipeline.Look

enum class Aspect(val title: String, val ratio: Float?) {
    FULL("4:3", null),
    WIDE("16:9", 16f / 9f),
    SQUARE("1:1", 1f),
}

/** Настройки, сохраняемые между запусками; изменения сразу видны в интерфейсе. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("cezar", Context.MODE_PRIVATE)

    private var version by mutableStateOf(0)

    private fun <T> read(block: () -> T): T {
        version
        return block()
    }

    private fun write(block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        version++
    }

    private inline fun <reified E : Enum<E>> enumOf(key: String, default: E): E =
        enumValues<E>().firstOrNull { it.name == prefs.getString(key, null) } ?: default

    private fun flag(key: String, default: Boolean) = read { prefs.getBoolean(key, default) }
    private fun number(key: String, default: Float) = read { prefs.getFloat(key, default) }

    var aiEnabled: Boolean
        get() = flag("ai", true)
        set(v) = write { putBoolean("ai", v) }
    var profile: Profile
        get() = read { enumOf("profile", Profile.ADVANCED) }
        set(v) = write { putString("profile", v.name) }
    var style: Style
        get() = read { enumOf("style", Style.NATURAL) }
        set(v) = write { putString("style", v.name) }
    var accelerator: Accelerator
        get() = read { enumOf("accelerator", Accelerator.AUTO) }
        set(v) = write { putString("accelerator", v.name) }
    var grid: Boolean
        get() = flag("grid", false)
        set(v) = write { putBoolean("grid", v) }
    var level: Boolean
        get() = flag("level", true)
        set(v) = write { putBoolean("level", v) }
    var physicalLenses: Boolean
        get() = flag("physical", false)
        set(v) = write { putBoolean("physical", v) }
    var zoomSteps: String
        get() = read { prefs.getString("zoomSteps", "0.6 1 2 3 6 10 20 30")!! }
        set(v) = write { putString("zoomSteps", v) }

    /** С какого зума включать телевик; 0 — не переключать. */
    var teleFrom: Float
        get() = number("teleFrom", 2f)
        set(v) = write { putFloat("teleFrom", v) }
    /** Подпись модуля, который считать телевиком; пусто — выбрать самому. */
    var teleLens: String
        get() = read { prefs.getString("teleLens", "")!! }
        set(v) = write { putString("teleLens", v) }
    var uiScale: Float
        get() = number("uiScale", 0.85f)
        set(v) = write { putFloat("uiScale", v) }
    var filter: Filter
        get() = read { enumOf("filter", Filter.NONE) }
        set(v) = write { putString("filter", v.name) }
    var brand: Brand
        get() = read { enumOf("brand", Brand.CEZAR) }
        set(v) = write { putString("brand", v.name) }
    var cloudKey: String
        get() = read { prefs.getString("cloudKey", "")!! }
        set(v) = write { putString("cloudKey", v) }
    var cloudModel: String
        get() = read { prefs.getString("cloudModel", Gemini.models.first().first)!! }
        set(v) = write { putString("cloudModel", v) }
    var cloudSize: String
        get() = read { prefs.getString("cloudSize", "2K")!! }
        set(v) = write { putString("cloudSize", v) }
    /** Снимать три кадра и оставлять самый резкий. */
    var bestShot: Boolean
        get() = flag("bestShot", true)
        set(v) = write { putBoolean("bestShot", v) }
    var clarity: Float
        get() = number("clarity", 0.4f)
        set(v) = write { putFloat("clarity", v) }

    var threads: Int
        get() = read { prefs.getInt("threads", 0) }
        set(v) = write { putInt("threads", v) }
    var aspect: Aspect
        get() = read { enumOf("aspect", Aspect.FULL) }
        set(v) = write { putString("aspect", v.name) }
    var semantic: Boolean
        get() = flag("semantic", true)
        set(v) = write { putBoolean("semantic", v) }
    var faces: Boolean
        get() = flag("faces", true)
        set(v) = write { putBoolean("faces", v) }
    var glare: Float
        get() = number("glare", 0.5f)
        set(v) = write { putFloat("glare", v) }
    var blur: Float
        get() = number("blur", 0.5f)
        set(v) = write { putFloat("blur", v) }
    var audio: Boolean
        get() = flag("audio", true)
        set(v) = write { putBoolean("audio", v) }
    var videoQuality: String
        get() = read { prefs.getString("video", "1080p30")!! }
        set(v) = write { putString("video", v) }

    var maxZoom: Float
        get() = number("maxZoom", 30f)
        set(v) = write { putFloat("maxZoom", v) }
    var colorful: Boolean
        get() = flag("colorful", true)
        set(v) = write { putBoolean("colorful", v) }

    var custom: Recipe
        get() = read {
            Recipe(
                prefs.getBoolean("cDenoise", false),
                prefs.getFloat("cDenoiseStrength", 0.8f),
                Model.entries.firstOrNull { it.name == prefs.getString("cModel", Model.GENERAL.name) },
                prefs.getFloat("cStrength", 0.7f),
                prefs.getInt("cUpscale", 0),
                prefs.getInt("cFrames", 6),
            )
        }
        set(v) = write {
            putBoolean("cDenoise", v.denoiser)
            putFloat("cDenoiseStrength", v.denoiseStrength)
            putString("cModel", v.restorer?.name ?: "OFF")
            putFloat("cStrength", v.restoreStrength)
            putInt("cUpscale", v.upscale)
            putInt("cFrames", v.burstFrames)
        }

    /** Коэффициент поверх профиля: -1 — как в профиле, 0 — Auto, 1..4. */
    var upscaleOverride: Int
        get() = read { prefs.getInt("upscale", -1) }
        set(v) = write { putInt("upscale", v) }
    var lighting: Float
        get() = number("lighting", 1f)
        set(v) = write { putFloat("lighting", v) }

    var customLook: Look
        get() = Look(
            number("lShadows", 0.3f), number("lHighlights", 0.3f), number("lLocal", 0.2f),
            number("lSaturation", 0f), number("lContrast", 0f), number("lWarmth", 0f),
        )
        set(v) = write {
            putFloat("lShadows", v.shadows)
            putFloat("lHighlights", v.highlights)
            putFloat("lLocal", v.localContrast)
            putFloat("lSaturation", v.saturation)
            putFloat("lContrast", v.contrast)
            putFloat("lWarmth", v.warmth)
        }

    /** Итоговый цветовой характер с учётом силы работы со светом. */
    fun look(): Look {
        val base = if (style == Style.CUSTOM) customLook else style.look
        return base.copy(
            shadows = base.shadows * lighting,
            highlights = base.highlights * lighting,
            localContrast = base.localContrast * lighting,
        )
    }
}
