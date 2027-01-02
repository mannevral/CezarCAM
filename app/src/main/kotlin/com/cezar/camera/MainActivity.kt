package com.cezar.camera

import android.Manifest
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.ui.draw.clipToBounds
import com.cezar.camera.ink.InkMenu
import com.cezar.camera.ink.InkMenuItem
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import com.cezar.camera.ai.recipeFor
import com.cezar.camera.core.CaptureMode
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.OrientationEventListener
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cezar.camera.pipeline.Filter
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.cezar.camera.ink.inkHeader
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.cezar.camera.controls.ProPanel
import com.cezar.camera.core.CameraController
import com.cezar.camera.core.Lens
import com.cezar.camera.core.ShotSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var degrees = 0
    private lateinit var orientation: OrientationEventListener

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        orientation = object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o != ORIENTATION_UNKNOWN) degrees = (o + 45) / 90 * 90 % 360
            }
        }
        setContent {
            val settings = (application as CezarApp).settings
            CezarTheme(settings.colorful, settings.uiScale) { PermissionGate { degrees } }
        }
    }

    override fun onResume() {
        super.onResume()
        orientation.enable()
    }

    override fun onPause() {
        orientation.disable()
        super.onPause()
    }
}

@Composable
private fun PermissionGate(degrees: () -> Int) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
    }
    LaunchedEffect(Unit) { if (!granted) request.launch(Manifest.permission.CAMERA) }
    if (granted) App(degrees)
    else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Button(onClick = { request.launch(Manifest.permission.CAMERA) }) { Text("Разрешить камеру") }
    }
}

@Composable
private fun App(degrees: () -> Int) {
    val context = LocalContext.current.applicationContext
    val settings = (context as CezarApp).settings
    val processor = (context as CezarApp).processor
    val prefs = remember { context.getSharedPreferences("cezarcam_first_run", android.content.Context.MODE_PRIVATE) }
    var screen by remember { mutableStateOf("camera") }
    val savedTourStep = remember { prefs.getInt("tour_step", 0) }
    val resumedTourStep = if (savedTourStep == 1) 2 else savedTourStep
    var tourStep by remember { mutableIntStateOf(resumedTourStep) }
    LaunchedEffect(Unit) {
        if (resumedTourStep != savedTourStep) prefs.edit().putInt("tour_step", resumedTourStep).apply()
    }
    fun setTour(step: Int) {
        tourStep = step
        prefs.edit().putInt("tour_step", step).apply()
    }
    Box(Modifier.fillMaxSize()) {
        when (screen) {
            "settings" -> {
                BackHandler { screen = "camera"; if (tourStep == 1) setTour(2) }
                SettingsScreen(settings) { screen = "camera"; if (tourStep == 1) setTour(2) }
            }
            "gallery" -> GalleryScreen(processor) {
                screen = "camera"
                if (tourStep in 3..5) setTour(6)
            }
            else -> CameraScreen(degrees, settings, processor) { destination ->
                if (destination == "settings" && tourStep == 0) setTour(1)
                if (destination == "gallery" && tourStep == 2) setTour(3)
                screen = destination
            }
        }
        val showTour = (screen == "camera" && tourStep in 0..2) ||
            (screen == "gallery" && tourStep in 3..5) ||
            (screen == "camera" && tourStep in 6..7)
        if (showTour) InkTourOverlay(tourStep, onNext = {
            when (tourStep) {
                3, 4 -> setTour(tourStep + 1)
                5 -> setTour(6)
                6 -> setTour(7)
                else -> setTour(8)
            }
        })
    }
}

/** First-run walkthrough: black oil frame, dripping edges and heavy liquid pointer. */
@Composable
private fun InkTourOverlay(step: Int, onNext: () -> Unit) {
    val title: String
    val body: String
    val action: String?
    when (step) {
        0 -> { title = "Добро пожаловать в ČEZARCam"; body = "Это ваша камера. Начнём с настроек: здесь можно изменить обработку, цвет и поведение съёмки. Нажмите на каплю-меню внизу экрана."; action = null }
        2 -> { title = "Меню камеры"; body = "Через каплю можно открыть настройки или перейти к снимкам. Сейчас заглянем в галерею — нажмите на каплю и выберите «Галерея»."; action = null }
        3 -> { title = "Разделы галереи"; body = "Вверху находятся вкладки: «Все», «AI», «Оригиналы» и «Видео». Они помогают быстро отфильтровать нужные кадры."; action = "Дальше" }
        4 -> { title = "Ваши снимки"; body = "Здесь отображаются фотографии и видео. Нажмите на кадр, чтобы открыть его. Долгое нажатие включает выбор нескольких файлов."; action = "Дальше" }
        5 -> { title = "Просмотр и действия"; body = "В открытом снимке можно листать кадры, увеличивать изображение, сравнивать AI-версию с оригиналом, смотреть сведения, делиться или удалять."; action = "К камере" }
        6 -> { title = "Управление камерой"; body = "Сверху — свет и вспышка. Внизу — режимы фото и видео, переключение передней/основной камеры, фильтры, AI и кнопка съёмки."; action = "Дальше" }
        else -> { title = "Фокус, зум и яркость"; body = "Коснитесь объекта для фокусировки. Проведите по шкале зума влево или вправо — плавно измените увеличение; щипок тоже работает. После фокусировки проведите по видоискателю вверх или вниз, чтобы изменить яркость."; action = "Начать съёмку" }
    }
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val oil = Color(0xFF050505)
            val x = size.width * 0.86f
            val path = androidx.compose.ui.graphics.Path().apply { moveTo(x - 24f, size.height * 0.28f); cubicTo(x - 10f, size.height * 0.45f, x + 8f, size.height * 0.62f, x, size.height * 0.78f) }
            drawPath(path, oil, style = Stroke(width = 16f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
            drawCircle(oil, 16f, Offset(x, size.height * 0.78f))
            drawLine(oil, Offset(x, size.height * 0.78f), Offset(x - 30f, size.height * 0.75f), 14f)
            drawLine(oil, Offset(x, size.height * 0.78f), Offset(x + 30f, size.height * 0.75f), 14f)
            // Several pointers identify the controls discussed on the current screen.
            val targets = when (step) {
                3 -> listOf(Offset(size.width * 0.5f, size.height * 0.16f))
                4 -> listOf(Offset(size.width * 0.28f, size.height * 0.48f), Offset(size.width * 0.72f, size.height * 0.48f), Offset(size.width * 0.5f, size.height * 0.72f))
                5 -> listOf(Offset(size.width * 0.5f, size.height * 0.12f), Offset(size.width * 0.5f, size.height * 0.88f))
                6 -> listOf(Offset(size.width * 0.5f, size.height * 0.12f), Offset(size.width * 0.5f, size.height * 0.88f))
                7 -> listOf(Offset(size.width * 0.5f, size.height * 0.78f), Offset(size.width * 0.82f, size.height * 0.55f))
                else -> emptyList()
            }
            targets.forEach { target ->
                val from = Offset(target.x, (target.y - 72f).coerceAtLeast(24f))
                drawLine(oil, from, target, 11f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                drawCircle(oil, 12f, target)
            }
            for (edge in listOf(0f, size.width)) {
                val dir = if (edge == 0f) 1f else -1f
                val wave = androidx.compose.ui.graphics.Path().apply { moveTo(edge, 0f); cubicTo(edge + dir * 42f, size.height * 0.2f, edge - dir * 15f, size.height * 0.4f, edge + dir * 25f, size.height * 0.6f); cubicTo(edge + dir * 45f, size.height * 0.8f, edge, size.height * 0.9f, edge + dir * 20f, size.height); lineTo(edge, size.height); close() }
                drawPath(wave, oil)
                for (i in 0..3) { val y = size.height * (0.18f + i * 0.2f); drawLine(oil, Offset(edge + dir * 20f, y), Offset(edge + dir * 20f, y + 42f), 9f, cap = androidx.compose.ui.graphics.StrokeCap.Round); drawCircle(oil, 6f, Offset(edge + dir * 20f, y + 44f)) }
            }
        }
        Surface(Modifier.align(Alignment.Center).padding(horizontal = 42.dp, vertical = 24.dp), color = Color(0xFF050505), contentColor = Color.White, shape = RoundedCornerShape(8.dp), shadowElevation = 22.dp, border = androidx.compose.foundation.BorderStroke(2.dp, Color(0xFF252525))) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("ČEZAR CAM  /  QUICK GUIDE", color = Color(0xFF999999), style = MaterialTheme.typography.labelSmall)
                Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFD0D0D0))
                if (action != null) Button(onClick = onNext, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF252525), contentColor = Color.White)) { Text(action) }
            }
        }
    }
}

@Composable
private fun CameraScreen(degrees: () -> Int, settings: AppSettings, processor: Processor, open: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Запуск…") }
    val controller = remember {
        CameraController(
            context.applicationContext,
            onStatus = { status = it },
            onSaved = { _, info -> status = info },
            onCaptured = processor::submit,
        )
    }
    DisposableEffect(Unit) { onDispose { controller.release() } }
    // Свернули — отдаём камеру, вернулись — открываем заново.
    val owner = context as ComponentActivity
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) controller.resume()
            if (event == Lifecycle.Event.ON_PAUSE) controller.pause()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    val lenses = remember(settings.physicalLenses) { Lens.list(controller.manager, settings.physicalLenses) }
    if (lenses.isEmpty()) {
        Text("Камеры не найдены")
        return
    }
    val main = lenses.firstOrNull { !it.isFront } ?: lenses.first()
    var base by remember(lenses) { mutableStateOf(main) }
    var mode by remember { mutableStateOf(CaptureMode.PHOTO) }
    val videoMode = mode == CaptureMode.VIDEO
    var pro by remember { mutableStateOf(false) }
    var timer by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }
    var recording by remember { mutableStateOf(false) }
    controller.onRecording = { recording = it }

    // Телевик ищется среди всех модулей, включая физические сенсоры логической камеры.
    var teleFailed by remember { mutableStateOf(false) }
    val tele = remember(lenses, settings.teleLens) { findTele(Lens.list(controller.manager, true), main, settings.teleLens) }
    val teleRatio = if (tele != null && main.equivalentFocal > 0f) tele.equivalentFocal / main.equivalentFocal else 1f
    val autoTele = !videoMode && !teleFailed && tele != null && settings.teleFrom > 0f && base.sameAs(main)
    val teleAt = maxOf(settings.teleFrom, teleRatio)

    var total by remember(base) { mutableFloatStateOf(1f) }
    var onTele by remember(base) { mutableStateOf(false) }
    val useTele = autoTele && onTele
    val lens = if (useTele) tele!! else base
    val ratio = if (useTele) teleRatio else 1f
    controller.onLensFailed = {
        if (tele != null && it.sameAs(tele)) {
            teleFailed = true
            onTele = false
            status = "Телевик не открылся отдельно, зум идёт через основную камеру"
        }
    }

    // Физический сенсор зумируется только вырезкой; в видео вырезки нет.
    val hardwareMax = if (lens.physicalId == null) lens.zoomRange.upper else 1f
    val zoomMin = if (base.physicalId == null) base.zoomRange.lower else 1f
    val videoMax = if (lens.physicalId == null) lens.zoomRange.upper else 1f
    val zoomMax = maxOf(if (videoMode) videoMax else maxOf(settings.maxZoom, hardwareMax), zoomMin)
    val local = total.coerceIn(zoomMin, zoomMax) / ratio
    val optical = local.coerceIn(if (lens.physicalId == null) lens.zoomRange.lower else 1f, maxOf(hardwareMax, 1f))
    val digital = if (videoMode) 1f else (local / optical).coerceAtLeast(1f)

    var manual by remember(lens.openId, lens.physicalId) { mutableStateOf(ShotSettings()) }
    val shot = manual.copy(zoom = optical, digital = digital)
    LaunchedEffect(shot, lens.openId, lens.physicalId) { controller.update(shot) }

    fun zoom(value: Float) {
        val wanted = value.coerceIn(zoomMin, zoomMax)
        total = wanted
        // Запас на возврат, чтобы камера не переключалась туда-сюда на самой границе.
        onTele = if (onTele) wanted >= maxOf(teleAt * 0.92f, teleRatio) else wanted >= teleAt
    }

    var zoomOpen by remember { mutableStateOf(false) }
    var filterOpen by remember { mutableStateOf(false) }
    var lensMenu by remember { mutableStateOf(false) }
    LaunchedEffect(zoomOpen, total) {
        if (zoomOpen) {
            delay(4000)
            zoomOpen = false
        }
    }

    var focus by remember(lens.openId, lens.physicalId) { mutableStateOf<Offset?>(null) }
    var focused by remember { mutableStateOf<Boolean?>(null) }
    controller.onFocus = { ok -> if (ok == null) focus = null else focused = ok }

    // Крупная степень приближения, пока она меняется.
    var zoomShown by remember { mutableStateOf(false) }
    var lastZoom by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(total) {
        if (total != lastZoom) {
            lastZoom = total
            zoomShown = true
            delay(1200)
            zoomShown = false
        }
    }
    // Яркость, заданная у точки фокуса, действует, пока жива сама точка.
    var tapEv by remember(lens.openId, lens.physicalId) { mutableStateOf(false) }
    LaunchedEffect(focus) {
        if (focus == null && tapEv) {
            tapEv = false
            manual = manual.copy(ev = 0)
        }
    }

    var statusVisible by remember { mutableStateOf(true) }
    LaunchedEffect(status) {
        statusVisible = true
        delay(5000)
        statusVisible = false
    }
    var processingVisible by remember { mutableStateOf(false) }
    LaunchedEffect(processor.status, processor.busy) {
        processingVisible = processor.status.isNotEmpty()
        if (!processor.busy) {
            delay(8000)
            processingVisible = false
        }
    }

    val frame = if (videoMode) lens.videoPreviewSize else lens.previewSize
    val option = lens.videoOptions.firstOrNull { it.title == settings.videoQuality } ?: lens.videoOptions.firstOrNull()
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) settings.audio = false
    }
    LaunchedEffect(videoMode) {
        if (videoMode && settings.audio &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) microphone.launch(Manifest.permission.RECORD_AUDIO)
    }

    // Обработчики жестов живут дольше одной перерисовки, им нужны свежие значения.
    val pinch by rememberUpdatedState { factor: Float -> zoom(total * factor) }
    val dragZoom by rememberUpdatedState { amount: Float, width: Int ->
        val span = kotlin.math.ln(zoomMax / zoomMin)
        zoom(total * kotlin.math.exp(amount / width * span * 0.22f))
    }
    val dragExposure by rememberUpdatedState { amount: Float, height: Int ->
        val range = lens.evRange
        if (focus != null && range != null && !manual.manualExposure) {
            tapEv = true
            controller.holdFocus()
            val delta = (-amount / height * (range.upper - range.lower)).roundToInt()
            manual = manual.copy(ev = (manual.ev + delta).coerceIn(range.lower, range.upper))
        }
    }
    val tap by rememberUpdatedState { point: Offset, width: Int, height: Int ->
        zoomOpen = false
        filterOpen = false
        focus = point
        focused = null
        if (tapEv) {
            tapEv = false
            manual = manual.copy(ev = 0)
        }
        if (manual.focusDiopters != null) manual = manual.copy(focusDiopters = null)
        controller.focusAt(0.5f + (point.x / width - 0.5f) / digital, 0.5f + (point.y / height - 0.5f) / digital)
    }

    val shade = Color.Black.copy(alpha = 0.5f)
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().inkHeader(underStatusBar = true)
                .horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (lens.hasFlash) Chip("Свет", shot.torch) { manual = manual.copy(torch = !manual.torch) }
            Chip(if (timer == 0) "Таймер" else "$timer с", timer != 0) { timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } }
            Chip("Сетка", settings.grid) { settings.grid = !settings.grid }
            Chip("PRO", pro) { pro = !pro }
            Box {
                Chip(if (useTele) "Телевик" else moduleName(base), false, enabled = !recording) { lensMenu = true }
                DropdownMenu(lensMenu, onDismissRequest = { lensMenu = false }) {
                    lenses.forEach { item ->
                        DropdownMenuItem(
                            text = { Text((if (item.sameAs(base)) "✓ " else "") + item.label) },
                            onClick = {
                                lensMenu = false
                                base = item
                            },
                        )
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Видоискатель повторяет пропорции кадра: видно ровно то, что будет на снимке.
            Box(
                Modifier.aspectRatio(frame.height.toFloat() / frame.width)
                    .clipToBounds()
                    .pointerInput(Unit) { detectTransformGestures { _, _, factor, _ -> if (factor != 1f) pinch(factor) } }
                    .pointerInput(lens.openId, lens.physicalId, lens.evRange, manual.manualExposure) {
                        detectVerticalDragGestures { change, amount ->
                            if (focus != null && lens.evRange != null && !manual.manualExposure) {
                                change.consume()
                                dragExposure(amount, size.height)
                            }
                        }
                    }
                    .pointerInput(Unit) { detectTapGestures { tap(it, size.width, size.height) } }
            ) {
                key(lens.openId, lens.physicalId, frame) { Viewfinder(lens, frame, digital, settings.filter, controller) }
                val crop = settings.aspect.ratio
                if (!videoMode && crop != null) Canvas(Modifier.fillMaxSize()) {
                    // Затемняется то, что будет обрезано в обработанном фото.
                    val dim = Color.Black.copy(alpha = 0.6f)
                    val h = minOf(this.size.height, this.size.width * crop)
                    val w = h / crop
                    val x = (this.size.width - w) / 2
                    val y = (this.size.height - h) / 2
                    drawRect(dim, Offset.Zero, Size(this.size.width, y))
                    drawRect(dim, Offset(0f, y + h), Size(this.size.width, y))
                    drawRect(dim, Offset(0f, y), Size(x, h))
                    drawRect(dim, Offset(x + w, y), Size(x, h))
                }
                if (settings.grid) Canvas(Modifier.fillMaxSize()) {
                    for (i in 1..2) {
                        val x = size.width * i / 3
                        val y = size.height * i / 3
                        drawLine(Color.White.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, size.height))
                        drawLine(Color.White.copy(alpha = 0.5f), Offset(0f, y), Offset(size.width, y))
                    }
                }
                if (settings.level) Level()
                focus?.let { point ->
                    Canvas(Modifier.fillMaxSize()) {
                        val color = when (focused) {
                            true -> Color.Green
                            false -> Color(0xFFFF8A65)
                            null -> Color.White
                        }
                        drawCircle(color, 34.dp.toPx(), point, style = Stroke(2.dp.toPx()))
                        drawCircle(color, 3.dp.toPx(), point)
                    }
                    val range = lens.evRange
                    if (range != null && !manual.manualExposure) {
                        Brightness(point, manual.ev, range.lower, range.upper, lens.evStep) { value ->
                            tapEv = true
                            controller.holdFocus()
                            manual = manual.copy(ev = value)
                        }
                    }
                }
            }
            if (zoomShown) Text(
                "%.1f×".format(total), Modifier.background(shade, CircleShape).padding(horizontal = 22.dp, vertical = 10.dp),
                color = Color.White, style = MaterialTheme.typography.headlineMedium,
            )
            if (countdown > 0) Text("$countdown", style = MaterialTheme.typography.displayLarge, color = Color.White)

            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (statusVisible) Text(
                    status, Modifier.padding(top = 4.dp).background(shade, CircleShape).padding(horizontal = 10.dp, vertical = 2.dp),
                    color = Color.White, style = MaterialTheme.typography.labelSmall,
                )
                if (processingVisible) Row(
                    Modifier.padding(top = 4.dp).background(shade, CircleShape).padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(processor.status, Modifier.weight(1f, fill = false), color = Color.White, style = MaterialTheme.typography.labelSmall)
                    if (processor.busy) Text(
                        "Отмена", Modifier.clickable(onClick = processor::cancel).padding(start = 10.dp),
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (pro) ProPanel(lens, shot) { manual = it }
                if (filterOpen) Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp)) {
                    Brand.entries.forEach { item ->
                        Pill(item.title, settings.brand == item, Modifier.padding(end = 6.dp)) { settings.choose(item) }
                    }
                }
                if (filterOpen) Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Filter.entries.forEach { item ->
                        Pill(item.title, settings.filter == item, Modifier.padding(end = 6.dp)) { settings.filter = item }
                    }
                }
                if (zoomMax > zoomMin) {
                    if (zoomOpen) Column(Modifier.fillMaxWidth().background(shade, RoundedCornerShape(24.dp)).padding(8.dp)) {
                        // Логарифмическая шкала: малые значения не сжимаются у левого края.
                        val span = kotlin.math.ln(zoomMax / zoomMin)
                        Slider(
                            value = (kotlin.math.ln(total.coerceIn(zoomMin, zoomMax) / zoomMin) / span).coerceIn(0f, 1f),
                            onValueChange = { zoom(zoomMin * kotlin.math.exp(it * span)) },
                        )
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            settings.zoomSteps.split(' ').mapNotNull { it.replace(',', '.').toFloatOrNull() }
                                .filter { it >= zoomMin - 0.01f && it <= zoomMax + 0.01f }
                                .forEach { step ->
                                    Pill(
                                        step.toString().removeSuffix(".0") + "×",
                                        kotlin.math.abs(total - step) < 0.05f,
                                        Modifier.padding(end = 6.dp),
                                    ) { zoom(step) }
                                }
                        }
                    } else Box(
                        Modifier.clip(CircleShape)
                            .background(shade)
                            .pointerInput(zoomMin, zoomMax) {
                                detectHorizontalDragGestures { change, amount ->
                                    change.consume()
                                    dragZoom(amount, size.width)
                                }
                            }
                            .clickable { zoomOpen = true }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("%.1f×".format(total) + if (useTele) " · теле" else "", color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        Column(Modifier.fillMaxWidth().inkFooter()) {
            if (videoMode) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                lens.videoOptions.forEach { item ->
                    Pill(item.title, item == option, Modifier.padding(end = 6.dp), enabled = !recording) {
                        settings.videoQuality = item.title
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                CaptureMode.entries.forEach { item ->
                    Text(
                        item.title,
                        Modifier.clip(CircleShape).clickable(enabled = !recording) { mode = item }.padding(horizontal = 10.dp, vertical = 6.dp),
                        color = if (mode == item) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    )
                }
            }
            Box(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                Row(Modifier.align(Alignment.CenterStart).padding(start = 12.dp)) {
                    Pill("⟲", false, Modifier.padding(end = 6.dp), enabled = !recording) {
                        lenses.firstOrNull { it.isFront != base.isFront }?.let { base = it }
                    }
                    Pill("Фильтр", settings.filter != Filter.NONE) { filterOpen = !filterOpen }
                }
                Shutter(videoMode, recording, countdown == 0, Modifier.align(Alignment.Center)) {
                    if (videoMode) {
                        if (recording) controller.stopVideo()
                        else option?.let {
                            val audio = settings.audio &&
                                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            controller.startVideo(it, degrees(), audio)
                        }
                    } else scope.launch {
                        for (second in timer downTo 1) {
                            countdown = second
                            delay(1000)
                        }
                        countdown = 0
                        val frames = if (mode == CaptureMode.NIGHT) recipeFor(settings.profile, settings.custom).burstFrames else 1
                        controller.capture(degrees(), mode, frames, settings.bestShot)
                    }
                }
                Pill("AI", settings.aiEnabled, Modifier.align(Alignment.CenterEnd).padding(end = 84.dp)) {
                    settings.aiEnabled = !settings.aiEnabled
                }
            }
        }
    }
    // Капля-меню вместо кнопок «Галерея» и «Настройки».
    if (!recording) Box(Modifier.fillMaxSize().navigationBarsPadding()) {
        InkMenu(
            listOf(
                InkMenuItem("gallery", "Галерея", Icons.Filled.Star),
                InkMenuItem("settings", "Настройки", Icons.Filled.Settings),
            ),
            current = null,
            onSelect = open,
        )
    }
    }
}

/** Ползунок яркости рядом с точкой фокуса: тянуть вверх или вниз. */
@Composable
private fun Brightness(point: Offset, value: Int, lower: Int, upper: Int, step: Float, onChange: (Int) -> Unit) {
    val density = LocalDensity.current
    val width = 48.dp
    val height = 170.dp
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    var view by remember { mutableStateOf(IntSize.Zero) }
    var drag by remember { mutableFloatStateOf(0f) }
    Box(Modifier.fillMaxSize().onSizeChanged { view = it }) {
        val place = with(density) {
            // Справа от кольца, а у правого края — слева.
            val right = point.x + 46.dp.toPx()
            val x = if (right + width.toPx() > view.width) point.x - 46.dp.toPx() - width.toPx() else right
            val y = (point.y - height.toPx() / 2).coerceIn(0f, maxOf(0f, view.height - height.toPx()))
            IntOffset(x.toInt(), y.toInt())
        }
        Column(
            Modifier.offset { place }.size(width, height)
                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(24.dp))
                // Касание по ползунку не должно переносить фокус.
                .pointerInput(Unit) { detectTapGestures { } }
                .pointerInput(lower, upper) {
                    detectVerticalDragGestures(onDragStart = { drag = current.toFloat() }) { pointer, amount ->
                        pointer.consume()
                        drag = (drag - amount / size.height * (upper - lower)).coerceIn(lower.toFloat(), upper.toFloat())
                        change(drag.roundToInt())
                    }
                }
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("☀", color = Color(0xFFFFD54F))
            Canvas(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp)) {
                val x = size.width / 2
                drawLine(Color.White.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, size.height), 3f)
                val at = size.height * (upper - value) / (upper - lower).toFloat()
                drawCircle(Color(0xFFFFD54F), 9.dp.toPx(), Offset(x, at))
            }
            Text("%+.1f".format(value * step), color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Полупрозрачная кнопка поверх видоискателя. */
@Composable
private fun Chip(text: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(
        text,
        Modifier.clip(CircleShape)
            .background(if (selected) colors.primary else Color.Black.copy(alpha = 0.5f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        color = if (selected) colors.onPrimary else Color.White,
        style = MaterialTheme.typography.labelMedium, maxLines = 1,
    )
}

private fun moduleName(lens: Lens) = when {
    lens.isFront -> "Фронт"
    lens.equivalentFocal > 0f -> "%.0f мм".format(lens.equivalentFocal)
    else -> "Камера"
}

/** Самый длиннофокусный задний модуль (или выбранный в настройках), заметно длиннее основного. */
fun findTele(all: List<Lens>, main: Lens, chosen: String): Lens? {
    val back = all.filter { !it.isFront && !it.sameAs(main) }
    back.firstOrNull { it.label == chosen }?.let { return it }
    return back.filter { main.equivalentFocal > 0f && it.equivalentFocal >= main.equivalentFocal * 1.5f }
        .maxByOrNull { it.equivalentFocal }
}

/** Линия горизонта по датчику гравитации; зеленеет, когда телефон ровно. */
@Composable
private fun BoxScope.Level() {
    val context = LocalContext.current
    var roll by remember { mutableFloatStateOf(0f) }
    DisposableEffect(Unit) {
        val manager = context.getSystemService(SensorManager::class.java)
        val sensor = manager.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val (x, y) = event.values
                // Когда телефон лежит плашмя, горизонт не определён.
                if (x * x + y * y > 9f) {
                    val angle = Math.toDegrees(kotlin.math.atan2(x, y).toDouble()).toFloat()
                    roll += (angle - 90f * kotlin.math.round(angle / 90f) - roll) * 0.3f
                }
            }
            override fun onAccuracyChanged(s: Sensor?, accuracy: Int) = Unit
        }
        sensor?.let { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        onDispose { manager.unregisterListener(listener) }
    }
    Canvas(Modifier.matchParentSize()) {
        val color = if (kotlin.math.abs(roll) < 1f) Color.Green else Color.White.copy(alpha = 0.7f)
        rotate(roll) {
            drawLine(color, Offset(center.x - size.width / 6, center.y), Offset(center.x + size.width / 6, center.y), 3f)
        }
    }
}

@Composable
private fun Viewfinder(lens: Lens, size: android.util.Size, digital: Float, filter: Filter, controller: CameraController) {
    AndroidView(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        factory = { context ->
            TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        texture.setDefaultBufferSize(size.width, size.height)
                        configurePreviewTransform(this@apply, lens, size, tag as? Float ?: 1f)
                        controller.open(lens, Surface(texture))
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                        configurePreviewTransform(this@apply, lens, size, tag as? Float ?: 1f)
                    }

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        controller.close()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
        update = { view ->
            view.tag = digital
            view.setLayerPaint(
                if (filter == Filter.NONE) null
                else Paint().apply { colorFilter = ColorMatrixColorFilter(filter.previewMatrix()) },
            )
            if (view.isAvailable) configurePreviewTransform(view, lens, size, digital)
        },
    )
}

/**
 * TextureView сам поворачивает кадр сенсора под вертикальный экран и растягивает его на всю область.
 * Повторный поворот на ориентацию сенсора клал картинку набок, поэтому здесь только масштаб.
 * Поворот нужен лишь если система всё же повернула окно (планшеты, складные).
 */
private fun configurePreviewTransform(view: TextureView, lens: Lens, size: android.util.Size, digital: Float) {
    val width = view.width.toFloat()
    val height = view.height.toFloat()
    if (width <= 0 || height <= 0) return
    val rotation = view.display?.rotation ?: Surface.ROTATION_0
    val bufferW = size.width.toFloat()
    val bufferH = size.height.toFloat()
    val sideways = lens.sensorOrientation % 180 != 0
    val matrix = Matrix()
    if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
        val viewRect = RectF(0f, 0f, width, height)
        val bufferRect = RectF(0f, 0f, bufferH, bufferW)
        bufferRect.offset(viewRect.centerX() - bufferRect.centerX(), viewRect.centerY() - bufferRect.centerY())
        matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
        val scale = maxOf(height / bufferH, width / bufferW)
        matrix.postScale(scale, scale, width / 2, height / 2)
        matrix.postRotate(90f * (rotation - 2), width / 2, height / 2)
    } else {
        val contentW = if (sideways) bufferH else bufferW
        val contentH = if (sideways) bufferW else bufferH
        val scale = minOf(width / contentW, height / contentH)
        matrix.setScale(contentW * scale / width, contentH * scale / height, width / 2, height / 2)
        if (rotation == Surface.ROTATION_180) matrix.postRotate(180f, width / 2, height / 2)
    }
    matrix.postScale(digital, digital, width / 2, height / 2)
    view.setTransform(matrix)
}
