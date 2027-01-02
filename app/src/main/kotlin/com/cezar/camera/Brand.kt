package com.cezar.camera

import com.cezar.camera.pipeline.Filter
import com.cezar.camera.pipeline.Look

/**
 * «Обработка как у…»: готовые наборы света, цвета, фильтра и чёткости в духе известных телефонов.
 * Это приближения ČEZAR, а не алгоритмы производителей.
 */
enum class Brand(
    val title: String,
    val note: String,
    val look: Look,
    val filter: Filter,
    val clarity: Float,
    /** Добавка к заданию для Online AI. */
    val prompt: String,
) {
    CEZAR("ČEZAR", "естественно и чётко", Look(0.3f, 0.3f, 0.2f, 0.05f), Filter.NONE, 0.4f, "Natural, true-to-life colors."),
    VIVO(
        "как vivo", "портретный цвет, мягкие света", Look(0.4f, 0.4f, 0.2f, 0.12f, 0.08f, 0.08f), Filter.Z_CRISP, 0.35f,
        "Color science in the style of vivo Zeiss flagships: clean contrast, pleasant skin tones.",
    ),
    OPPO(
        "как OPPO", "тёплый спокойный тон", Look(0.35f, 0.45f, 0.2f, 0.05f, 0f, 0.1f), Filter.H_NATURAL, 0.35f,
        "Color science in the style of OPPO Hasselblad flagships: soft highlight rolloff, natural warm tones.",
    ),
    XIAOMI(
        "как Xiaomi", "глубокие тени и объём", Look(0.15f, 0.35f, 0.3f, 0f, 0.15f, 0.05f), Filter.L_CLASSIC, 0.45f,
        "Color science in the style of Xiaomi Leica flagships: rich shadows, depth, restrained saturation.",
    ),
    SAMSUNG(
        "как Samsung", "ярко и сочно", Look(0.5f, 0.4f, 0.35f, 0.35f, 0.15f), Filter.NONE, 0.6f,
        "Look in the style of Samsung Galaxy flagships: bright, vivid, very sharp.",
    ),
    IPHONE(
        "как iPhone", "ровный свет, тёплая кожа", Look(0.5f, 0.5f, 0.15f, 0.05f, 0f, 0.12f), Filter.NONE, 0.3f,
        "Look in the style of iPhone: balanced HDR, slightly warm, realistic skin.",
    ),
    PIXEL(
        "как Pixel", "контраст и холодные тени", Look(0.35f, 0.55f, 0.45f, 0f, 0.2f, -0.08f), Filter.NONE, 0.55f,
        "Look in the style of Google Pixel: strong HDR, crisp local contrast, slightly cool.",
    ),
}

fun AppSettings.choose(next: Brand) {
    brand = next
    customLook = next.look
    style = com.cezar.camera.ai.Style.CUSTOM
    filter = next.filter
    clarity = next.clarity
}
