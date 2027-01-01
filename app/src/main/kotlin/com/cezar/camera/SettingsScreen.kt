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
import androidx.compose.ui.unit.dp
import com.cezar.camera.ai.*
import kotlin.concurrent.thread
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(settings: AppSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    var test by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
        TextButton(onClick = onBack) { Text("‹ Камера") }
        Title("AI Engine")
        Toggle("AI Enhance после съёмки", settings.aiEnabled) { settings.aiEnabled = it }
        Profile.entries.forEach { p ->
            Row(Modifier.fillMaxWidth().clickable { settings.profile = p }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(settings.profile == p, onClick = { settings.profile = p })
                Column {
                    Text(p.title)
                    Text(p.subtitle, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val recipe = recipeFor(settings.profile, settings.custom)
        Hint(
            "Этапы: " + listOfNotNull(
                Model.SCUNET.title.takeIf { recipe.denoiser },
                recipe.restorer?.title,
                "увеличение " + if (recipe.upscale == 0) "Auto" else "×${recipe.upscale}",
                "серия в ночном режиме: ${recipe.burstFrames}",
            ).joinToString(" → ")
        )

        Button(enabled = test != "Тест…", onClick = {
            test = "Тест…"
            val threads = settings.threads
            val app = context.applicationContext
            thread {
                val text = runCatching {
                    val device = Device(app)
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
                        }.getOrElse { "${a.title}: не запустился" }
                    }
                    lines.joinToString("\n") + "\nОЗУ %.1f ГБ. Рекомендуется: ".format(device.totalRam / 1e9) +
                        device.recommend(best).title
                }.getOrElse { "Тест не прошёл: ${it.message}" }
                android.os.Handler(app.mainLooper).post { test = text }
            }
        }) { Text("Проверить телефон") }
        if (test.isNotEmpty()) Hint(test)

        Title("AI Upscaling")
        Chips(listOf(-1 to "Из профиля", 0 to "Auto", 1 to "1×", 2 to "2×", 3 to "3×", 4 to "4×"), settings.upscaleOverride) {
            settings.upscaleOverride = it
        }
        Hint("Итоговое разрешение ограничено свободной памятью и 100 Мп. Фактический размер пишется после обработки.")

        if (settings.profile == Profile.CUSTOM) {
            val c = settings.custom
            Title("Custom AI")
            Toggle("Шумоподавление SCUNet", c.denoiser) { settings.custom = c.copy(denoiser = it) }
            if (c.denoiser) Level("Сила шумоподавления", c.denoiseStrength) { settings.custom = c.copy(denoiseStrength = it) }
            Text("Модель деталей и увеличения")
            Chips(listOf(null to "Выкл", Model.GENERAL_WDN to "WDN (мягкая)", Model.GENERAL to "General"), c.restorer) {
                settings.custom = c.copy(restorer = it)
            }
            Level("Сила восстановления", c.restoreStrength) { settings.custom = c.copy(restoreStrength = it) }
            Text("Увеличение")
            Chips(listOf(0 to "Auto", 1 to "1×", 2 to "2×", 3 to "3×", 4 to "4×"), c.upscale) {
                settings.custom = c.copy(upscale = it)
            }
            Text("Кадров в ночном режиме: ${c.burstFrames}")
            Slider(c.burstFrames.toFloat(), { settings.custom = c.copy(burstFrames = it.roundToInt()) }, valueRange = 2f..8f, steps = 5)
        }

        Title("Модели в APK")
        Model.entries.forEach { m ->
            val size = remember { m.sizeIn(context) }
            Text(m.title)
            Hint(
                "${m.task}\n" + (size?.let { "%.1f МБ".format(it / 1e6) } ?: "НЕ ВКЛЮЧЕНА в эту сборку") +
                    " · память ${m.ram} (оценка) · ${m.license}"
            )
        }

        Text("Ускоритель")
        Accelerator.entries.forEach { a ->
            Row(Modifier.fillMaxWidth().clickable { settings.accelerator = a }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(settings.accelerator == a, onClick = { settings.accelerator = a })
                Text(a.title)
            }
        }
        Hint("NPU и GPU через QNN есть только на Snapdragon. SCUNet в режиме «Авто» считается на CPU.")
        Text("Потоки CPU: " + if (settings.threads == 0) "авто" else settings.threads.toString())
        Slider(
            settings.threads.toFloat(), { settings.threads = it.roundToInt() },
            valueRange = 0f..8f, steps = 7,
        )

        Title("Сцена, лица, блики")
        Toggle("Небо и растения (правила по цвету, не ИИ)", settings.semantic) { settings.semantic = it }
        Toggle("Свет на лицах (поиск лиц: YuNet)", settings.faces) { settings.faces = it }
        Level("Смягчение бликов (алгоритм)", settings.glare) { settings.glare = it }
        Level("Размытие фона в портрете", settings.blur) { settings.blur = it }
        Hint("Маска человека: PP-HumanSeg (Apache-2.0). Детектор лиц: YuNet (MIT). Восстановления лиц нейросетью нет.")

        Title("Свет и цвет")
        Chips(Style.entries.map { it to it.title }, settings.style) { settings.style = it }
        Level("Сила работы со светом", settings.lighting) { settings.lighting = it }
        if (settings.style == Style.CUSTOM) {
            val l = settings.customLook
            Level("Тени", l.shadows) { settings.customLook = l.copy(shadows = it) }
            Level("Света", l.highlights) { settings.customLook = l.copy(highlights = it) }
            Level("Локальный контраст", l.localContrast) { settings.customLook = l.copy(localContrast = it) }
            Level("Насыщенность", l.saturation, -1f..1f) { settings.customLook = l.copy(saturation = it) }
            Level("Контраст", l.contrast, -1f..1f) { settings.customLook = l.copy(contrast = it) }
            Level("Теплота", l.warmth, -1f..1f) { settings.customLook = l.copy(warmth = it) }
        }
        Hint("Это обычные алгоритмы, не нейросети.")

        Title("Камера")
        Text("Соотношение сторон обработанного фото")
        Chips(Aspect.entries.map { it to it.title }, settings.aspect) { settings.aspect = it }
        Toggle("Звук в видео", settings.audio) { settings.audio = it }
        Toggle("Сетка", settings.grid) { settings.grid = it }
        Toggle("Горизонт (датчик гравитации)", settings.level) { settings.level = it }
        Toggle("Показывать физические сенсоры", settings.physicalLenses) { settings.physicalLenses = it }
        var steps by remember { mutableStateOf(settings.zoomSteps) }
        OutlinedTextField(
            steps,
            onValueChange = { steps = it; settings.zoomSteps = it },
            label = { Text("Кнопки зума через пробел") },
            modifier = Modifier.fillMaxWidth(),
        )
        Hint("Показываются только значения, доступные выбранной камере.")
    }
}

@Composable
private fun Title(text: String) =
    Text(text, Modifier.padding(top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Hint(text: String) =
    Text(text, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall)

@Composable
private fun Toggle(title: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Switch(value, onCheckedChange = onChange)
    }
}

@Composable
private fun Level(title: String, value: Float, range: ClosedFloatingPointRange<Float> = 0f..1f, onChange: (Float) -> Unit) {
    Text("$title: ${(value * 100).roundToInt()}%")
    Slider(value, onValueChange = onChange, valueRange = range)
}

@Composable
private fun <T> Chips(items: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        items.forEach { (value, title) ->
            FilterChip(value == selected, onClick = { onSelect(value) }, label = { Text(title) }, modifier = Modifier.padding(end = 6.dp))
        }
    }
}
