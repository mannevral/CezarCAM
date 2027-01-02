package com.cezar.camera

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import android.hardware.camera2.CameraManager
import com.cezar.camera.ai.*
import com.cezar.camera.core.Lens
import com.cezar.camera.pipeline.Filter
import com.cezar.camera.ink.InkTree
import com.cezar.camera.ink.inkHeader
import kotlin.concurrent.thread
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(settings: AppSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    var test by remember { mutableStateOf("") }
    var steps by remember { mutableStateOf(settings.zoomSteps) }
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().statusBarsPadding().inkHeader(underStatusBar = true)) {
            TextButton(onClick = onBack) { Text("‹ Настройки", style = MaterialTheme.typography.titleLarge) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            InkTree("AI Engine") {
                node { Toggle("AI Enhance после съёмки", settings.aiEnabled) { settings.aiEnabled = it } }
                Profile.entries.forEach { p ->
                    node { Choice(p.title, p.subtitle, settings.profile == p) { settings.profile = p } }
                }
                node {
                    val recipe = recipeFor(settings.profile, settings.custom)
                    Hint(
                        "Этапы: " + listOfNotNull(
                            Model.SCUNET.title.takeIf { recipe.denoiser },
                            recipe.restorer?.title,
                            "увеличение " + if (recipe.upscale == 0) "Auto" else "×${recipe.upscale}",
                            "ночная серия: ${recipe.burstFrames}",
                        ).joinToString(" → ")
                    )
                }
                node {
                    Column {
                        Text("AI Upscaling")
                        Chips(
                            listOf(-1 to "Из профиля", 0 to "Auto", 1 to "1×", 2 to "2×", 3 to "3×", 4 to "4×"),
                            settings.upscaleOverride,
                        ) { settings.upscaleOverride = it }
                        Hint("Ограничено свободной памятью и 100 Мп. Фактический размер пишется после обработки.")
                    }
                }
            }
            InkTree("Online AI", open = settings.profile == Profile.ONLINE) {
                node {
                    Hint(
                        "Работает, когда выбран профиль Online AI. Снимок уходит на серверы Google. " +
                            "Нужен ключ из aistudio.google.com с включённой оплатой: бесплатного тарифа у картиночных моделей нет, " +
                            "одно фото 2K стоит примерно 0,05–0,1 $ (цены могут меняться)."
                    )
                }
                node {
                    var key by remember { mutableStateOf(settings.cloudKey) }
                    OutlinedTextField(
                        key,
                        onValueChange = { key = it.trim(); settings.cloudKey = key },
                        label = { Text("API-ключ Gemini") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                node { Chips(Gemini.models, settings.cloudModel) { settings.cloudModel = it } }
                node { Chips(listOf("1K" to "1K", "2K" to "2K", "4K" to "4K"), settings.cloudSize) { settings.cloudSize = it } }
                node {
                    var answer by remember { mutableStateOf("") }
                    val app = context.applicationContext
                    Column {
                        Button(onClick = {
                            answer = "Проверка…"
                            val key = settings.cloudKey
                            val model = settings.cloudModel
                            thread {
                                val text = Gemini.check(key, model)
                                android.os.Handler(app.mainLooper).post { answer = text }
                            }
                        }) { Text("Проверить ключ") }
                        if (answer.isNotEmpty()) Hint(answer)
                    }
                }
            }
            InkTree("Обработка как у…") {
                Brand.entries.forEach { b ->
                    node { Choice(b.title, b.note, settings.brand == b) { settings.choose(b) } }
                }
                node { Hint("Наборы света, цвета и чёткости в духе этих телефонов. Алгоритмы самих производителей закрыты и сюда не входят.") }
            }
            if (settings.profile == Profile.CUSTOM) InkTree("Custom AI") {
                val c = settings.custom
                node { Toggle("Шумоподавление SCUNet", c.denoiser) { settings.custom = c.copy(denoiser = it) } }
                if (c.denoiser) node { Level("Сила шумоподавления", c.denoiseStrength) { settings.custom = c.copy(denoiseStrength = it) } }
                node {
                    Column {
                        Text("Модель деталей и увеличения")
                        Chips(listOf(null to "Выкл", Model.GENERAL_WDN to "WDN", Model.GENERAL to "General", Model.DETAIL to "Детали"), c.restorer) {
                            settings.custom = c.copy(restorer = it)
                        }
                    }
                }
                node { Level("Сила восстановления", c.restoreStrength) { settings.custom = c.copy(restoreStrength = it) } }
                node {
                    Column {
                        Text("Увеличение")
                        Chips(listOf(0 to "Auto", 1 to "1×", 2 to "2×", 3 to "3×", 4 to "4×"), c.upscale) {
                            settings.custom = c.copy(upscale = it)
                        }
                    }
                }
                node {
                    Column {
                        Text("Кадров в ночном режиме: ${c.burstFrames}")
                        Slider(c.burstFrames.toFloat(), { settings.custom = c.copy(burstFrames = it.roundToInt()) }, valueRange = 2f..8f, steps = 5)
                    }
                }
            }
            InkTree("Ускорение") {
                Accelerator.entries.forEach { a ->
                    node { Choice(a.title, null, settings.accelerator == a) { settings.accelerator = a } }
                }
                node {
                    Column {
                        Text("Потоки CPU: " + if (settings.threads == 0) "авто" else settings.threads.toString())
                        Slider(settings.threads.toFloat(), { settings.threads = it.roundToInt() }, valueRange = 0f..8f, steps = 7)
                    }
                }
                node {
                    Column {
                        Button(enabled = test != "Тест…", onClick = {
                            test = "Тест…"
                            val threads = settings.threads
                            val app = context.applicationContext
                            thread {
                                val text = runCatching { benchmark(app, threads) }.getOrElse { "Тест не прошёл: ${it.message}" }
                                android.os.Handler(app.mainLooper).post { test = text }
                            }
                        }) { Text("Проверить телефон") }
                        if (test.isNotEmpty()) Hint(test)
                    }
                }
            }
            InkTree("Модели в APK") {
                Model.entries.forEach { m ->
                    node {
                        val size = remember { m.sizeIn(context) }
                        Column {
                            Text(m.title)
                            Hint(
                                "${m.task}\n" + (size?.let { "%.1f МБ".format(it / 1e6) } ?: "НЕТ в этой сборке") +
                                    " · память ${m.ram} (оценка) · ${m.license}"
                            )
                        }
                    }
                }
                listOf("pphumanseg.onnx" to "PP-HumanSeg (портрет) · Apache-2.0", "yunet.onnx" to "YuNet (лица) · MIT").forEach { (file, title) ->
                    node {
                        val present = remember { Sessions.has(context, file) }
                        Text(title + if (present) "" else " · НЕТ в этой сборке")
                    }
                }
            }
            InkTree("Сцена, лица, блики") {
                node { Toggle("Небо и растения (по цвету, не ИИ)", settings.semantic) { settings.semantic = it } }
                node { Toggle("Свет на лицах (YuNet)", settings.faces) { settings.faces = it } }
                node { Level("Смягчение бликов", settings.glare) { settings.glare = it } }
                node { Level("Размытие фона в портрете", settings.blur) { settings.blur = it } }
            }
            InkTree("Фильтры и чёткость") {
                Filter.entries.forEach { f ->
                    node { Choice(f.title, f.note, settings.filter == f) { settings.filter = f } }
                }
                node { Level("Чёткость (резкость, не ИИ)", settings.clarity) { settings.clarity = it } }
                node { Hint("Фильтры — цветокоррекция ČEZAR в духе этих камер, не официальные профили. К видео не применяются.") }
            }
            InkTree("Свет и цвет") {
                node { Chips(Style.entries.map { it to it.title }, settings.style) { settings.style = it } }
                node { Level("Сила работы со светом", settings.lighting) { settings.lighting = it } }
                if (settings.style == Style.CUSTOM) {
                    val l = settings.customLook
                    node { Level("Тени", l.shadows) { settings.customLook = l.copy(shadows = it) } }
                    node { Level("Света", l.highlights) { settings.customLook = l.copy(highlights = it) } }
                    node { Level("Локальный контраст", l.localContrast) { settings.customLook = l.copy(localContrast = it) } }
                    node { Level("Насыщенность", l.saturation, -1f..1f) { settings.customLook = l.copy(saturation = it) } }
                    node { Level("Контраст", l.contrast, -1f..1f) { settings.customLook = l.copy(contrast = it) } }
                    node { Level("Теплота", l.warmth, -1f..1f) { settings.customLook = l.copy(warmth = it) } }
                }
            }
            InkTree("Камера") {
                node {
                    Column {
                        Text("Соотношение сторон фото")
                        Chips(Aspect.entries.map { it to it.title }, settings.aspect) { settings.aspect = it }
                    }
                }
                node {
                    Column {
                        Text("Максимальный зум: ${settings.maxZoom.roundToInt()}×")
                        Slider(settings.maxZoom, { settings.maxZoom = it.roundToInt().toFloat() }, valueRange = 10f..50f)
                        Hint("Выше аппаратного предела это вырезка из кадра, детали дорисовывает Real-ESRGAN.")
                    }
                }
                node {
                    OutlinedTextField(
                        steps,
                        onValueChange = { steps = it; settings.zoomSteps = it },
                        label = { Text("Значения в панели зума, через пробел") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                node {
                    Column {
                        Text(if (settings.teleFrom > 0f) "Телевик с %.1f×".format(settings.teleFrom) else "Телевик: не переключать")
                        Slider(
                            settings.teleFrom,
                            { settings.teleFrom = if (it < 1.25f) 0f else (it * 2).roundToInt() / 2f },
                            valueRange = 1f..10f,
                        )
                        val modules = remember { Lens.list(context.getSystemService(CameraManager::class.java), true) }
                        val main = modules.firstOrNull { !it.isFront }
                        val found = main?.let { findTele(modules, it, settings.teleLens) }
                        Hint(
                            if (found == null) "Отдельный телевик телефон приложениям не отдаёт: модуль переключает сама система."
                            else "Телевик: ${found.label}, ≈%.0f мм".format(found.equivalentFocal) +
                                ". Раньше своего фокусного он не включится."
                        )
                        Chips(
                            listOf("" to "Авто") + modules.filter { !it.isFront && main != null && !it.sameAs(main) }
                                .map { it.label to it.label },
                            settings.teleLens,
                        ) { settings.teleLens = it }
                    }
                }
                node { Toggle("Лучший из 3 кадров (резче)", settings.bestShot) { settings.bestShot = it } }
                node {
                    val sizes = remember {
                        Lens.list(context.getSystemService(CameraManager::class.java), false)
                            .firstOrNull { !it.isFront }?.videoOptions?.joinToString { it.title }.orEmpty()
                    }
                    Hint(
                        "Видео, которое камера отдаёт приложениям: $sizes. " +
                            if ("8K" in sizes) "" else "8K этот телефон сторонним приложениям не отдаёт."
                    )
                }
                node { Toggle("Сетка", settings.grid) { settings.grid = it } }
                node { Toggle("Горизонт", settings.level) { settings.level = it } }
                node { Toggle("Физические сенсоры", settings.physicalLenses) { settings.physicalLenses = it } }
                node { Toggle("Звук в видео", settings.audio) { settings.audio = it } }
            }
            InkTree("Оформление") {
                node {
                    Column {
                        var scale by remember { mutableFloatStateOf(settings.uiScale) }
                        Text("Масштаб интерфейса: ${(scale * 100).roundToInt()}%")
                        // Применяется после отпускания, иначе ползунок уезжает из-под пальца.
                        Slider(
                            scale, { scale = it }, valueRange = 0.7f..1.2f,
                            onValueChangeFinished = { settings.uiScale = scale },
                        )
                    }
                }
                node { Toggle("Цветная нефть", settings.colorful) { settings.colorful = it } }
                node { Hint("Стиль ink machine из ČEZAR Devices. Идея дизайна «нефти»: Нарезанный (мод MargyT).") }
            }
        }
    }
}

private fun benchmark(context: android.content.Context, threads: Int): String {
    val device = Device(context)
    val options = listOfNotNull(
        Accelerator.QNN_NPU.takeIf { Sessions.isQualcomm },
        Accelerator.QNN_GPU.takeIf { Sessions.isQualcomm },
        Accelerator.CPU, Accelerator.XNNPACK, Accelerator.NNAPI,
    )
    var best = Long.MAX_VALUE
    val lines = options.map { a ->
        runCatching {
            val (ms, backend) = device.benchmark(a, threads)
            best = minOf(best, ms)
            "${a.title}: $ms мс на тайл ($backend)"
        }.getOrElse { "${a.title}: не запустился (${it.message})" }
    }
    return lines.joinToString("\n") + "\nОЗУ %.1f ГБ. Рекомендуется: ".format(device.totalRam / 1e9) +
        device.recommend(best).title
}

@Composable
private fun Hint(text: String) =
    Text(text, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Choice(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RadioButton(selected, onClick = onClick)
    }
}

@Composable
private fun Toggle(title: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Switch(value, onCheckedChange = onChange)
    }
}

@Composable
private fun Level(title: String, value: Float, range: ClosedFloatingPointRange<Float> = 0f..1f, onChange: (Float) -> Unit) {
    Column {
        Text("$title: ${(value * 100).roundToInt()}%")
        Slider(value, onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun <T> Chips(items: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
        items.forEach { (value, title) ->
            Pill(title, value == selected, Modifier.padding(end = 6.dp)) { onSelect(value) }
        }
    }
}
