package com.cezar.camera

import android.Manifest
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.ui.draw.clipToBounds
import com.cezar.camera.ink.InkMenu
import com.cezar.camera.ink.InkMenuItem
import com.cezar.camera.ink.inkHeader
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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import com.cezar.camera.ai.recipeFor
import com.cezar.camera.core.CaptureMode
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.OrientationEventListener
import android.graphics.Matrix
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
            CezarTheme(settings.colorful) { PermissionGate { degrees } }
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
    var screen by remember { mutableStateOf("camera") }
    when (screen) {
        "settings" -> {
            BackHandler { screen = "camera" }
            SettingsScreen(settings) { screen = "camera" }
        }
        "gallery" -> GalleryScreen(processor) { screen = "camera" }
        else -> CameraScreen(degrees, settings, processor) { screen = it }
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

    val lenses = remember(settings.physicalLenses) { Lens.list(controller.manager, settings.physicalLenses) }
    if (lenses.isEmpty()) {
        Text("Камеры не найдены")
        return
    }
    var lens by remember(lenses) { mutableStateOf(lenses.firstOrNull { !it.isFront } ?: lenses.first()) }
    var shot by remember(lens) { mutableStateOf(ShotSettings()) }
    var mode by remember { mutableStateOf(CaptureMode.PHOTO) }
    var pro by remember { mutableStateOf(false) }
    var timer by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }
    var recording by remember { mutableStateOf(false) }
    controller.onRecording = { recording = it }
    val videoMode = mode == CaptureMode.VIDEO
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

    fun change(value: ShotSettings) {
        shot = value
        controller.update(value)
    }
    // Физический сенсор зумируется только вырезкой; в видео вырезки нет.
    val hardware = lens.zoomRange
    val hardwareMax = if (lens.physicalId == null) hardware.upper else 1f
    val zoomMin = if (lens.physicalId == null) hardware.lower else 1f
    val zoomMax = if (videoMode) maxOf(hardwareMax, zoomMin) else maxOf(settings.maxZoom, hardwareMax)
    val total = shot.zoom * shot.digital
    fun zoom(value: Float) {
        val wanted = value.coerceIn(zoomMin, zoomMax)
        val optical = wanted.coerceAtMost(maxOf(hardwareMax, zoomMin))
        change(shot.copy(zoom = optical, digital = (wanted / optical).coerceAtLeast(1f)))
    }
    LaunchedEffect(videoMode) { if (videoMode && shot.digital > 1f) zoom(shot.zoom) }
    // Обработчики жестов живут дольше одной перерисовки, им нужны свежие значения.
    val pinch by rememberUpdatedState { factor: Float -> zoom(shot.zoom * shot.digital * factor) }
    val tap by rememberUpdatedState { x: Float, y: Float ->
        controller.focusAt(0.5f + (x - 0.5f) / shot.digital, 0.5f + (y - 0.5f) / shot.digital)
    }
    LaunchedEffect(lens) { controller.update(shot) }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().inkHeader(underStatusBar = true)
                .horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            lenses.forEach { item ->
                Pill(item.label, item == lens, Modifier.padding(end = 6.dp), enabled = !recording) { lens = item }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Видоискатель повторяет пропорции кадра: видно ровно то, что будет на снимке.
            val ratio = frame.height.toFloat() / frame.width
            Box(
                Modifier.aspectRatio(ratio)
                    .clipToBounds()
                    .pointerInput(lens) { detectTransformGestures { _, _, factor, _ -> if (factor != 1f) pinch(factor) } }
                    .pointerInput(lens) {
                        detectTapGestures { tap(it.x / size.width, it.y / size.height) }
                    }
            ) {
                key(lens, frame) { Viewfinder(lens, frame, shot.digital, controller) }
                val crop = settings.aspect.ratio
                if (!videoMode && crop != null) Canvas(Modifier.fillMaxSize()) {
                    // Затемняется то, что будет обрезано в обработанном фото.
                    val shade = Color.Black.copy(alpha = 0.6f)
                    val h = minOf(this.size.height, this.size.width * crop)
                    val w = h / crop
                    val x = (this.size.width - w) / 2
                    val y = (this.size.height - h) / 2
                    drawRect(shade, Offset.Zero, Size(this.size.width, y))
                    drawRect(shade, Offset(0f, y + h), Size(this.size.width, y))
                    drawRect(shade, Offset(0f, y), Size(x, h))
                    drawRect(shade, Offset(x + w, y), Size(x, h))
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
            }
            if (countdown > 0) Text("$countdown", style = MaterialTheme.typography.displayLarge)
        }
        Text(status, Modifier.align(Alignment.CenterHorizontally).padding(2.dp), style = MaterialTheme.typography.bodySmall)
        if (processor.status.isNotEmpty()) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(processor.status, Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                if (processor.busy) TextButton(onClick = processor::cancel) { Text("Отмена") }
            }
        }

        Column(Modifier.fillMaxWidth().inkFooter()) {
            if (zoomMax > zoomMin) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("%.1f×".format(total), Modifier.width(56.dp), color = MaterialTheme.colorScheme.primary)
                    // Логарифмическая шкала: малые значения не сжимаются у левого края.
                    val span = kotlin.math.ln(zoomMax / zoomMin)
                    Slider(
                        value = (kotlin.math.ln(total / zoomMin) / span).coerceIn(0f, 1f),
                        onValueChange = { zoom(zoomMin * kotlin.math.exp(it * span)) },
                    )
                }
                val steps = settings.zoomSteps.split(' ').mapNotNull { it.replace(',', '.').toFloatOrNull() }
                    .filter { it >= zoomMin - 0.01f && it <= zoomMax + 0.01f }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    steps.forEach { step ->
                        Pill(
                            step.toString().removeSuffix(".0") + "×",
                            kotlin.math.abs(total - step) < 0.05f,
                            Modifier.padding(end = 6.dp),
                        ) { zoom(step) }
                    }
                }
            }
            if (pro) ProPanel(lens, shot, ::change)
            if (videoMode) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp)) {
                lens.videoOptions.forEach { item ->
                    Pill(item.title, item == option, Modifier.padding(end = 6.dp), enabled = !recording) {
                        settings.videoQuality = item.title
                    }
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
                CaptureMode.entries.forEach { item ->
                    Pill(item.title, mode == item, Modifier.padding(end = 6.dp), enabled = !recording) { mode = item }
                }
                Pill("AI", settings.aiEnabled) { settings.aiEnabled = !settings.aiEnabled }
            }
            Text(
                if (settings.aiEnabled) "${settings.profile.title} · ${settings.style.title}" else "AI выключен",
                Modifier.align(Alignment.CenterHorizontally),
                style = MaterialTheme.typography.labelSmall,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = { pro = !pro }) { Text(if (pro) "PRO ✓" else "PRO") }
                TextButton(onClick = { settings.grid = !settings.grid }) { Text(if (settings.grid) "Сетка ✓" else "Сетка") }
                TextButton(onClick = { timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } }) { Text("Таймер $timer с") }
                if (lens.hasFlash) TextButton(onClick = { change(shot.copy(torch = !shot.torch)) }) {
                    Text(if (shot.torch) "Свет ✓" else "Свет")
                }
            }
            Box(Modifier.fillMaxWidth().padding(6.dp)) {
                Pill("⟲", false, Modifier.align(Alignment.CenterStart).padding(start = 20.dp), enabled = !recording) {
                    lenses.firstOrNull { it.isFront != lens.isFront }?.let { lens = it }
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
                        for (s in timer downTo 1) {
                            countdown = s
                            delay(1000)
                        }
                        countdown = 0
                        val frames = if (mode == CaptureMode.NIGHT) recipeFor(settings.profile, settings.custom).burstFrames else 1
                        controller.capture(degrees(), mode, frames)
                    }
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
private fun Viewfinder(lens: Lens, size: android.util.Size, digital: Float, controller: CameraController) {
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
