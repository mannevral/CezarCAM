package com.cezar.camera.ai

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.cezar.camera.pipeline.Look

enum class Profile(val title: String, val subtitle: String) {
    LITE("Lite AI", "Для слабых устройств"),
    BALANCED("Balanced AI", "Для средних смартфонов"),
    ADVANCED("Advanced AI", "Для мощных смартфонов"),
    ULTRA("Ultra AI", "Для самых мощных флагманов"),
    CUSTOM("Custom AI", "Ручная настройка"),
    ONLINE("Online AI", "Gemini через интернет: свой ключ, платно, фото уходит в Google"),
}

/** upscale: 0 — Auto, иначе 1..4. */
data class Recipe(
    val denoiser: Boolean,
    val denoiseStrength: Float,
    val restorer: Model?,
    val restoreStrength: Float,
    val upscale: Int,
    val burstFrames: Int,
)

enum class Style(val title: String, val look: Look) {
    NATURAL("Natural", Look(shadows = 0.3f, highlights = 0.3f, localContrast = 0.2f, saturation = 0.05f)),
    VIVID("Vivid", Look(shadows = 0.35f, highlights = 0.35f, localContrast = 0.35f, saturation = 0.35f, contrast = 0.25f)),
    CINEMATIC("Cinematic", Look(shadows = 0.15f, highlights = 0.6f, saturation = -0.2f, contrast = 0.35f, warmth = 0.4f)),
    NEUTRAL("Neutral", Look()),
    CUSTOM("Custom", Look()),
}

fun recipeFor(profile: Profile, custom: Recipe): Recipe = when (profile) {
    Profile.LITE -> Recipe(false, 0f, Model.GENERAL_WDN, 0.5f, 1, 4)
    Profile.BALANCED -> Recipe(false, 0f, Model.GENERAL, 0.9f, 1, 6)
    Profile.ADVANCED -> Recipe(false, 0f, Model.DETAIL, 1f, 1, 6)
    Profile.ULTRA -> Recipe(false, 0f, Model.DETAIL, 1f, 2, 8)
    Profile.CUSTOM -> custom
    // Локальные сети не нужны: обработка на сервере.
    Profile.ONLINE -> Recipe(false, 0f, null, 0f, 1, 4)
}

fun autoUpscale(inputPixels: Long): Int = when {
    inputPixels < 3_000_000 -> 4
    inputPixels < 9_000_000 -> 2
    else -> 1
}

class Device(private val context: Context) {
    val totalRam: Long
    val availableRam: Long
    val lowMemory: Boolean

    init {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        totalRam = info.totalMem
        availableRam = info.availMem
        lowMemory = info.lowMemory
    }

    /** См. PowerManager.THERMAL_STATUS_*. */
    val thermal: Int get() = context.getSystemService(PowerManager::class.java).currentThermalStatus

    /** Реальный замер: время одного тайла лёгкой модели и что при этом подключилось. */
    fun benchmark(accelerator: Accelerator, threads: Int): Pair<Long, String> =
        OnnxModel(context, Model.GENERAL, accelerator, threads).use { model ->
            val input = FloatArray(3 * model.tile * model.tile) { (it % 97) / 97f }
            model.run(input)
            val start = SystemClock.elapsedRealtime()
            model.run(input)
            (SystemClock.elapsedRealtime() - start) to model.backend
        }

    /** Пороги выбраны оценочно и требуют проверки на разных телефонах. */
    fun recommend(tileMs: Long): Profile {
        val gb = totalRam / 1_000_000_000.0
        return when {
            gb >= 11 && tileMs < 500 -> Profile.ULTRA
            gb >= 7 && tileMs < 900 -> Profile.ADVANCED
            gb >= 5 && tileMs < 2000 -> Profile.BALANCED
            else -> Profile.LITE
        }
    }
}
