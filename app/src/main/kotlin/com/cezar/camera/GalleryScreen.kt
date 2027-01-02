package com.cezar.camera

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.cezar.camera.ai.Profile
import com.cezar.camera.pipeline.Filter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class Item(val uri: Uri, val name: String, val added: Long, val video: Boolean) {
    val isAi get() = "_AI_" in name
    val base get() = name.substringBefore("_AI_").substringBeforeLast(".")
    val mime get() = if (video) "video/mp4" else if (name.endsWith(".dng")) "image/x-adobe-dng" else "image/jpeg"
}

private enum class Tab(val title: String) { ALL("Все"), AI("AI"), ORIGINAL("Оригиналы"), VIDEO("Видео") }

/** Файлы из DCIM/CEZAR, созданные этой установкой приложения. */
private fun load(context: Context): List<Item> {
    val list = mutableListOf<Item>()
    fun query(collection: Uri, video: Boolean) {
        context.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("DCIM/CEZAR%"),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                list += Item(ContentUris.withAppendedId(collection, c.getLong(0)), c.getString(1), c.getLong(2), video)
            }
        }
    }
    query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false)
    query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
    return list.sortedByDescending { it.added }
}

@Composable
private fun rememberThumbnail(item: Item): ImageBitmap? {
    val context = LocalContext.current
    return produceState<ImageBitmap?>(null, item.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(item.uri, Size(512, 512), null).asImageBitmap() }.getOrNull()
        }
    }.value
}

@Composable
private fun rememberPhoto(uri: Uri?, side: Int): ImageBitmap? {
    val context = LocalContext.current
    return produceState<ImageBitmap?>(null, uri, side) {
        if (uri == null) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > side) {
                        decoder.setTargetSize(info.size.width * side / longest, info.size.height * side / longest)
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap()
            }.getOrNull()
        } ?: value
    }.value
}

private fun share(context: Context, items: List<Item>) {
    if (items.isEmpty()) return
    val uris = ArrayList(items.map { it.uri })
    val type = if (items.all { it.video }) "video/*" else if (items.none { it.video }) "image/*" else "*/*"
    val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    send.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Поделиться"))
}

private fun delete(context: Context, items: List<Item>) {
    items.forEach { runCatching { context.contentResolver.delete(it.uri, null, null) } }
}

@Composable
fun GalleryScreen(processor: Processor, onBack: () -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var tab by remember { mutableStateOf(Tab.ALL) }
    var open by remember { mutableStateOf<Uri?>(null) }
    var selected by remember { mutableStateOf(setOf<Uri>()) }
    var confirm by remember { mutableStateOf(false) }
    val all = remember(refresh, processor.busy) { load(context) }
    val items = all.filter {
        when (tab) {
            Tab.ALL -> true
            Tab.AI -> it.isAi
            Tab.ORIGINAL -> !it.isAi && !it.video
            Tab.VIDEO -> it.video
        }
    }
    BackHandler {
        when {
            open != null -> open = null
            selected.isNotEmpty() -> selected = emptySet()
            else -> onBack()
        }
    }

    val start = items.indexOfFirst { it.uri == open }
    if (start >= 0) {
        Viewer(items, start, all, processor, close = { open = null }) { removed ->
            delete(context, listOf(removed))
            val i = items.indexOf(removed)
            open = (items.getOrNull(i + 1) ?: items.getOrNull(i - 1))?.uri
            refresh++
        }
        return
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected.isEmpty()) {
                TextButton(onClick = onBack) { Text("‹ Галерея", style = MaterialTheme.typography.titleLarge) }
                Spacer(Modifier.weight(1f))
                Text("${items.size}", Modifier.padding(end = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Action(Icons.Filled.Close, "Отменить выбор") { selected = emptySet() }
                Text("${selected.size}", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                Action(Icons.Filled.Share, "Поделиться") { share(context, all.filter { it.uri in selected }) }
                Action(Icons.Filled.Delete, "Удалить") { confirm = true }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)) {
            Tab.entries.forEach { t -> Pill(t.title, tab == t, Modifier.padding(end = 6.dp)) { tab = t } }
        }
        if (processor.status.isNotEmpty()) {
            Text(processor.status, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
        }
        if (processor.busy) TextButton(onClick = processor::cancel) { Text("Отменить обработку") }
        if (items.isEmpty()) Text("Здесь пока пусто", Modifier.padding(16.dp))
        LazyVerticalGrid(
            GridCells.Adaptive(118.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(items, key = { it.uri.toString() }) { item ->
                Tile(
                    item, item.uri in selected,
                    onClick = {
                        if (selected.isEmpty()) open = item.uri
                        else selected = if (item.uri in selected) selected - item.uri else selected + item.uri
                    },
                    onLongClick = { selected = selected + item.uri },
                )
            }
        }
    }
    if (confirm) Confirm("Удалить выбранное (${selected.size})?", { confirm = false }) {
        delete(context, all.filter { it.uri in selected })
        selected = emptySet()
        refresh++
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(item: Item, checked: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Box(
        Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        rememberThumbnail(item)?.let { Image(it, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (item.isAi) Badge("AI", Modifier.align(Alignment.BottomEnd))
        if (item.video) Badge("▶", Modifier.align(Alignment.BottomEnd))
        if (item.name.endsWith(".dng")) Badge("RAW", Modifier.align(Alignment.BottomStart))
        if (checked) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
            Badge("✓", Modifier.align(Alignment.TopEnd))
        }
    }
}

@Composable
private fun Badge(text: String, modifier: Modifier) {
    Text(
        text,
        modifier.padding(5.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
        color = Color.White, style = MaterialTheme.typography.labelSmall,
    )
}

@Composable
private fun Confirm(question: String, dismiss: () -> Unit, yes: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(question) },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                yes()
            }) { Text("Удалить") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Отмена") } },
    )
}

@Composable
private fun Action(icon: ImageVector, label: String, tint: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, label, tint = tint) }
}

/** Две половины кадра: левая пустая, правая залитая. */
private val CompareIcon = ImageVector.Builder("compare", 24.dp, 24.dp, 24f, 24f)
    .addPath(PathParser().parsePathString("M3,4h8v2H5v12h6v2H3z M13,4h8v16h-8z M11,1h2v22h-2z").toNodes(), fill = SolidColor(Color.Black))
    .build()

/** Просмотр на весь экран: листание, щипок, двойное касание, сравнение с оригиналом. */
@Composable
private fun Viewer(
    items: List<Item>,
    start: Int,
    all: List<Item>,
    processor: Processor,
    close: () -> Unit,
    remove: (Item) -> Unit,
) {
    val context = LocalContext.current
    val pager = rememberPagerState(initialPage = start) { items.size }
    val item = items[pager.currentPage.coerceIn(0, items.size - 1)]
    val original = all.firstOrNull { !it.isAi && !it.video && it.base == item.base && !it.name.endsWith(".dng") }
    var chrome by remember { mutableStateOf(true) }
    var compare by remember(item.uri) { mutableStateOf(false) }
    var zoomed by remember(item.uri) { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var enhance by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            pager,
            userScrollEnabled = !zoomed && !compare,
            key = { items[it].uri.toString() },
        ) { page ->
            val current = items[page]
            if (current.video) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                rememberThumbnail(current)?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                Button(onClick = {
                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(current.uri, "video/mp4")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    runCatching { context.startActivity(view) }
                }) { Text("▶ Смотреть") }
            } else {
                val isCurrent = page == pager.currentPage
                ZoomablePhoto(
                    // Полное разрешение только у открытого кадра, соседним хватает уменьшенной копии.
                    rememberPhoto(current.uri, if (isCurrent) 4096 else 1440),
                    if (isCurrent && compare) rememberPhoto(original?.uri, 4096) else null,
                    onTap = { chrome = !chrome },
                    onZoomed = { if (isCurrent) zoomed = it },
                )
            }
        }

        if (chrome) {
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).statusBarsPadding(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Action(Icons.Filled.ArrowBack, "Назад", Color.White, close)
                Text(
                    (if (item.isAi) "AI · " else "") +
                        SimpleDateFormat("d MMM, HH:mm", Locale("ru")).format(Date(item.added * 1000)),
                    Modifier.weight(1f), color = Color.White,
                )
                Text("${pager.currentPage + 1}/${items.size}", Modifier.padding(end = 14.dp), color = Color.White)
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.6f)).navigationBarsPadding()) {
                if (processor.status.isNotEmpty()) Text(
                    processor.status, Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                    color = Color.White, style = MaterialTheme.typography.labelSmall,
                )
                if (compare) Text(
                    "Слева оригинал, справа AI: тяните линию", Modifier.padding(horizontal = 14.dp),
                    color = Color.White, style = MaterialTheme.typography.labelSmall,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    val accent = MaterialTheme.colorScheme.primary
                    if (item.isAi && original != null) {
                        Action(CompareIcon, "Сравнить с оригиналом", if (compare) Color.Green else accent) { compare = !compare }
                    }
                    if (!item.video && original != null) Action(Icons.Filled.Star, "Улучшить") { enhance = true }
                    Action(Icons.Filled.Info, "Сведения") { info = true }
                    Action(Icons.Filled.Share, "Отправить") { share(context, listOf(item)) }
                    Action(Icons.Filled.Delete, "Удалить") { confirm = true }
                }
            }
        }
    }

    if (confirm) Confirm("Удалить этот файл?", { confirm = false }) { remove(item) }
    if (info) Info(item) { info = false }
    if (enhance && original != null) Enhance(processor, original) { enhance = false }
}

@Composable
private fun ZoomablePhoto(photo: ImageBitmap?, before: ImageBitmap?, onTap: () -> Unit, onZoomed: (Boolean) -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var split by remember { mutableFloatStateOf(0.5f) }
    val comparing by rememberUpdatedState(before != null)
    val tapped by rememberUpdatedState(onTap)
    val zoomed by rememberUpdatedState(onZoomed)

    fun apply(next: Float, pan: Offset, width: Int, height: Int) {
        scale = next.coerceIn(1f, 8f)
        val limitX = width * (scale - 1) / 2
        val limitY = height * (scale - 1) / 2
        offset = Offset((offset.x + pan.x).coerceIn(-limitX, limitX), (offset.y + pan.y).coerceIn(-limitY, limitY))
        zoomed(scale > 1.01f)
    }

    val transform = Modifier.fillMaxSize().graphicsLayer {
        scaleX = scale
        scaleY = scale
        translationX = offset.x
        translationY = offset.y
    }
    Box(
        Modifier.fillMaxSize().clipToBounds()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        // Один палец без увеличения отдаём листанию (или линии сравнения).
                        if (fingers > 1 || scale > 1.01f) {
                            apply(scale * event.calculateZoom(), event.calculatePan(), size.width, size.height)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (comparing && fingers == 1) {
                            val change = event.changes.first { it.pressed }
                            if (change.positionChanged()) {
                                split = (change.position.x / size.width).coerceIn(0f, 1f)
                                change.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { tapped() },
                    onDoubleTap = {
                        if (scale > 1.01f) apply(1f, Offset.Zero, size.width, size.height)
                        else apply(3f, Offset((size.width / 2 - it.x) * 2, (size.height / 2 - it.y) * 2), size.width, size.height)
                    },
                )
            }
    ) {
        photo?.let { Image(it, null, transform, contentScale = ContentScale.Fit) }
        before?.let {
            Box(
                Modifier.fillMaxSize().drawWithContent {
                    clipRect(right = size.width * split) { this@drawWithContent.drawContent() }
                    drawLine(Color.White, Offset(size.width * split, 0f), Offset(size.width * split, size.height), 2.dp.toPx())
                }
            ) {
                Image(it, null, transform, contentScale = ContentScale.Fit)
            }
        }
        if (scale > 1.01f) Text(
            "%.1f×".format(scale),
            Modifier.align(Alignment.Center).offset(y = (-180).dp)
                .background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 14.dp, vertical = 5.dp),
            color = Color.White, style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
private fun Info(item: Item, dismiss: () -> Unit) {
    val context = LocalContext.current
    val text = remember(item.uri) {
        val lines = mutableListOf(item.name)
        runCatching {
            context.contentResolver.openFileDescriptor(item.uri, "r")!!.use {
                lines += "%.1f МБ".format(it.statSize / 1e6)
            }
        }
        if (!item.video) runCatching {
            context.contentResolver.openInputStream(item.uri)!!.use { stream ->
                val exif = ExifInterface(stream)
                fun add(tag: String, label: String) {
                    exif.getAttribute(tag)?.let { lines += "$label: $it" }
                }
                add(ExifInterface.TAG_MODEL, "Камера")
                add(ExifInterface.TAG_ISO_SPEED_RATINGS, "ISO")
                add(ExifInterface.TAG_EXPOSURE_TIME, "Выдержка, с")
                add(ExifInterface.TAG_F_NUMBER, "Диафрагма f/")
                add(ExifInterface.TAG_FOCAL_LENGTH, "Фокусное")
                add(ExifInterface.TAG_USER_COMMENT, "Обработка")
            }
        }
        lines.joinToString("\n")
    }
    AlertDialog(
        onDismissRequest = dismiss,
        text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = dismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun Enhance(processor: Processor, original: Item, dismiss: () -> Unit) {
    val settings = (LocalContext.current.applicationContext as CezarApp).settings
    var profile by remember { mutableStateOf(settings.profile) }
    var portrait by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Обработать оригинал") },
        text = {
            Column {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Profile.entries.forEach { p -> Pill(p.title, profile == p, Modifier.padding(end = 6.dp)) { profile = p } }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Filter.entries.forEach { f ->
                        Pill(f.title, settings.filter == f, Modifier.padding(end = 6.dp)) { settings.filter = f }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Pill("Портрет", portrait) { portrait = !portrait }
                if (!settings.aiEnabled) Text("AI выключен: нейросети не запустятся", Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = {
            TextButton(enabled = !processor.busy, onClick = {
                processor.reprocess(original.uri, original.base, profile, portrait)
                dismiss()
            }) { Text("Обработать") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Отмена") } },
    )
}
