package com.cezar.camera

import android.Manifest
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

private val Lavender = Color(0xFFB9A6FF)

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
            MaterialTheme(colorScheme = darkColorScheme(primary = Lavender)) {
                Surface(Modifier.fillMaxSize(), color = Color.Black) { PermissionGate { degrees } }
            }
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
    if (granted) CameraScreen(degrees)
    else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Button(onClick = { request.launch(Manifest.permission.CAMERA) }) { Text("Разрешить камеру") }
    }
}

@Composable
private fun CameraScreen(degrees: () -> Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Запуск…") }
    var lastUri by remember { mutableStateOf<Uri?>(null) }
    val controller = remember {
        CameraController(
            context.applicationContext,
            onStatus = { status = it },
            onSaved = { uri, info -> lastUri = uri; status = info },
        )
    }
    DisposableEffect(Unit) { onDispose { controller.release() } }

    val lenses = remember { Lens.list(controller.manager) }
    if (lenses.isEmpty()) {
        Text("Камеры не найдены")
        return
    }
    var lens by remember { mutableStateOf(lenses.firstOrNull { !it.isFront } ?: lenses.first()) }
    var settings by remember { mutableStateOf(ShotSettings()) }
    var pro by remember { mutableStateOf(false) }
    val zoomOptions = listOf(1f, 1.5f, 2f, 2.5f, 3f, 4f, 5f, 7f, 10f, 15f, 20f, 30f, 50f, 100f)
    val preferences = remember { context.getSharedPreferences("camera_settings", android.content.Context.MODE_PRIVATE) }
    var zoomPresets by remember { mutableStateOf(preferences.getStringSet("zoom_presets", setOf("1.0", "2.0", "3.0", "5.0", "10.0"))?.mapNotNull { it.toFloatOrNull() }?.filter { it in zoomOptions }?.toSet()?.plus(1f) ?: setOf(1f, 2f, 3f, 5f, 10f)) }
    var showSettings by remember { mutableStateOf(false) }
    var grid by remember { mutableStateOf(false) }
    var timer by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }

    fun change(value: ShotSettings) {
        settings = value
        controller.update(value)
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
            lenses.forEach { item ->
                FilterChip(
                    selected = item == lens,
                    onClick = { lens = item; change(ShotSettings()) },
                    label = { Text(item.label) },
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Экран портретный, а размеры сенсора альбомные, поэтому стороны меняются местами.
            Box(Modifier.fillMaxSize()) {
                key(lens) { Viewfinder(lens, controller) }
                if (grid) Canvas(Modifier.fillMaxSize()) {
                    for (i in 1..2) {
                        val x = size.width * i / 3
                        val y = size.height * i / 3
                        drawLine(Color.White.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, size.height))
                        drawLine(Color.White.copy(alpha = 0.5f), Offset(0f, y), Offset(size.width, y))
                    }
                }
            }
            if (countdown > 0) Text("$countdown", style = MaterialTheme.typography.displayLarge)
        }
        Text(status, Modifier.align(Alignment.CenterHorizontally).padding(4.dp))

        val zoomRange = lens.zoomRange
        if (zoomRange.upper > zoomRange.lower) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Приближение", color = Color.White, modifier = Modifier.weight(1f))
                    Text("%.1f×".format(settings.zoom), color = Lavender, style = MaterialTheme.typography.titleLarge)
                }
                Slider(
                    value = settings.zoom.coerceIn(zoomRange.lower, zoomRange.upper),
                    onValueChange = { change(settings.copy(zoom = it)) },
                    valueRange = zoomRange.lower..zoomRange.upper,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    zoomPresets.sorted().filter { it >= zoomRange.lower && it <= zoomRange.upper }
                        .forEach { step ->
                            TextButton(onClick = { change(settings.copy(zoom = step)) }) {
                                Text((if (step % 1f == 0f) step.toInt().toString() else "%.1f".format(step)) + "×", color = if (kotlin.math.abs(settings.zoom-step)<0.05f) Lavender else Color.White)
                            }
                        }
                }
            }
        }
        if (pro) ProPanel(lens, settings, ::change)

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = { pro = !pro }) { Text(if (pro) "PRO ✓" else "PRO") }
            TextButton(onClick = { grid = !grid }) { Text(if (grid) "Сетка ✓" else "Сетка") }
            TextButton(onClick = { timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } }) {
                Text("Таймер $timer с")
            }
            if (lens.hasFlash) TextButton(onClick = { change(settings.copy(torch = !settings.torch)) }) {
                Text(if (settings.torch) "Свет ✓" else "Свет")
            }
            TextButton(onClick = { showSettings = true }) { Text("Настройки") }
        }
        Box(Modifier.fillMaxWidth().padding(12.dp)) {
            TextButton(
                enabled = lastUri != null,
                modifier = Modifier.align(Alignment.CenterStart),
                onClick = {
                    val view = Intent(Intent.ACTION_VIEW)
                        .setDataAndType(lastUri, "image/jpeg")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    runCatching { context.startActivity(view) }
                },
            ) { Text("Снимок") }
            Button(
                enabled = countdown == 0,
                modifier = Modifier.size(76.dp).align(Alignment.Center),
                onClick = {
                    scope.launch {
                        for (s in timer downTo 1) {
                            countdown = s
                            delay(1000)
                        }
                        countdown = 0
                        controller.capture(degrees())
                    }
                },
            ) {}
        }
    }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Настройки камеры") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Кнопки быстрого зума", style = MaterialTheme.typography.titleSmall)
                    Text("Выбери значения, которые будут отображаться под ползунком. Доступность зависит от выбранной камеры.", style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
                    zoomOptions.forEach { value ->
                        val available = value >= lens.zoomRange.lower && value <= lens.zoomRange.upper
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = value in zoomPresets,
                                enabled = available || value == 1f,
                                onCheckedChange = { checked ->
                                    val next = if (checked) zoomPresets + value else zoomPresets - value
                                    zoomPresets = next + 1f
                                    preferences.edit().putStringSet("zoom_presets", zoomPresets.map { it.toString() }.toSet()).apply()
                                }
                            )
                            Text(value.toString() + "×" + if (!available) " · недоступно на этой камере" else "", color = if (available) Color.White else Color.Gray)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSettings = false }) { Text("Готово") } },
        )
    }
}

@Composable
private fun Viewfinder(lens: Lens, controller: CameraController) {
    AndroidView(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        factory = { context ->
            TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        texture.setDefaultBufferSize(lens.previewSize.width, lens.previewSize.height)
                        configurePreviewTransform(this@apply, lens)
                        controller.open(lens, Surface(texture))
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                        configurePreviewTransform(this@apply, lens)
                    }

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        controller.close()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
        update = { view -> if (view.isAvailable) configurePreviewTransform(view, lens) },
    )
}

/** Rotates the landscape camera buffer into the portrait view and center-crops it without stretching. */
private fun configurePreviewTransform(view: TextureView, lens: Lens) {
    val width = view.width
    val height = view.height
    if (width <= 0 || height <= 0) return

    val displayDegrees = when (view.display?.rotation ?: android.view.Surface.ROTATION_0) {
        android.view.Surface.ROTATION_90 -> 90
        android.view.Surface.ROTATION_180 -> 180
        android.view.Surface.ROTATION_270 -> 270
        else -> 0
    }
    val rotation = if (lens.isFront) {
        (lens.sensorOrientation + displayDegrees) % 360
    } else {
        (lens.sensorOrientation - displayDegrees + 360) % 360
    }

    val centerX = width / 2f
    val centerY = height / 2f
    val viewRect = RectF(0f, 0f, width.toFloat(), height.toFloat())
    // Camera buffers are normally landscape; rotate their coordinate rectangle for portrait display.
    val bufferRect = if (rotation % 180 == 0) {
        RectF(0f, 0f, lens.previewSize.width.toFloat(), lens.previewSize.height.toFloat())
    } else {
        RectF(0f, 0f, lens.previewSize.height.toFloat(), lens.previewSize.width.toFloat())
    }
    bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
    val matrix = Matrix().apply {
        setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
        val bufferWidth = bufferRect.width()
        val bufferHeight = bufferRect.height()
        val scale = maxOf(width / bufferWidth, height / bufferHeight)
        postScale(scale, scale, centerX, centerY)
        postRotate(rotation.toFloat(), centerX, centerY)
    }
    view.setTransform(matrix)
}
