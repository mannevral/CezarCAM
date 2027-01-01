package com.cezar.camera

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.cezar.camera.ai.Profile
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class Photo(val uri: Uri, val name: String) {
    val isAi get() = "_AI_" in name
    val base get() = name.substringBefore("_AI_").substringBeforeLast(".")
}

private fun loadVideos(context: Context): List<Photo> {
    val list = mutableListOf<Photo>()
    context.contentResolver.query(
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME),
        "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
        arrayOf("DCIM/CEZAR%"),
        "${MediaStore.Video.Media.DATE_ADDED} DESC",
    )?.use { c ->
        while (c.moveToNext()) {
            list += Photo(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0)), c.getString(1))
        }
    }
    return list
}

/** Снимки из DCIM/CEZAR, созданные этой установкой приложения. */
private fun load(context: Context): List<Photo> {
    val list = mutableListOf<Photo>()
    context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME),
        "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
        arrayOf("DCIM/CEZAR%"),
        "${MediaStore.Images.Media.DATE_ADDED} DESC",
    )?.use { c ->
        while (c.moveToNext()) {
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
            list += Photo(uri, c.getString(1))
        }
    }
    return list
}

@Composable
private fun rememberBitmap(uri: Uri, side: Int): ImageBitmap? {
    val context = LocalContext.current
    val state = produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                    val scale = maxOf(1, maxOf(info.size.width, info.size.height) / side)
                    d.setTargetSampleSize(scale)
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap()
            }.getOrNull()
        }
    }
    return state.value
}

@Composable
fun GalleryScreen(processor: Processor, onBack: () -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<Uri?>(null) }
    val photos = remember(refresh, processor.busy) { load(context) }
    val selected = photos.firstOrNull { it.uri == open }
    BackHandler { if (open != null) open = null else onBack() }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
        TextButton(onClick = { if (open != null) open = null else onBack() }) { Text("‹ Назад") }
        if (processor.status.isNotEmpty()) Text(processor.status, style = MaterialTheme.typography.bodySmall)
        if (processor.busy) TextButton(onClick = processor::cancel) { Text("Отменить обработку") }
        if (selected == null) {
            if (photos.isEmpty()) Text("Пока нет снимков")
            LazyColumn {
                items(loadVideos(context), key = { it.uri.toString() }) { video ->
                    TextButton(onClick = {
                        val view = Intent(Intent.ACTION_VIEW).setDataAndType(video.uri, "video/mp4")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        runCatching { context.startActivity(view) }
                    }) { Text("▶ ${video.name}") }
                }
                items(photos, key = { it.uri.toString() }) { photo ->
                    Row(Modifier.fillMaxWidth().clickable { open = photo.uri }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        rememberBitmap(photo.uri, 240)?.let {
                            Image(it, null, Modifier.size(88.dp), contentScale = ContentScale.Crop)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(if (photo.isAi) "AI Enhanced" else "Оригинал")
                            Text(photo.name, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        } else Detail(selected, photos, processor) {
            open = null
            refresh++
        }
    }
}

@Composable
private fun ColumnScope.Detail(photo: Photo, all: List<Photo>, processor: Processor, deleted: () -> Unit) {
    val context = LocalContext.current
    val original = all.firstOrNull { !it.isAi && it.base == photo.base }
    val after = rememberBitmap(photo.uri, 2400)
    val before = if (photo.isAi && original != null) rememberBitmap(original.uri, 2400) else null
    var split by remember { mutableFloatStateOf(0.5f) }

    Box(Modifier.weight(1f).fillMaxWidth()) {
        after?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        before?.let {
            Image(
                it, null,
                Modifier.fillMaxSize().drawWithContent { clipRect(right = size.width * split) { this@drawWithContent.drawContent() } },
                contentScale = ContentScale.Fit,
            )
        }
    }
    if (before != null) {
        Text("Слева оригинал, справа AI")
        Slider(split, onValueChange = { split = it })
    }
    val exif = remember(photo.uri) {
        runCatching {
            context.contentResolver.openInputStream(photo.uri)!!.use { stream ->
                val e = ExifInterface(stream)
                EXIF_TAGS.drop(1).mapNotNull { tag -> e.getAttribute(tag)?.let { "$tag $it" } }.joinToString(" · ")
            }
        }.getOrDefault("")
    }
    Text(exif, style = MaterialTheme.typography.bodySmall)
    var profile by remember { mutableStateOf(Profile.BALANCED) }
    var portrait by remember { mutableStateOf(false) }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Profile.entries.forEach { p ->
            FilterChip(profile == p, onClick = { profile = p }, label = { Text(p.title) }, modifier = Modifier.padding(end = 6.dp))
        }
        FilterChip(portrait, onClick = { portrait = !portrait }, label = { Text("Портрет") })
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        TextButton(enabled = original != null && !processor.busy, onClick = {
            original?.let { processor.reprocess(it.uri, it.base, profile, portrait) }
        }) { Text("Обработать заново") }
        TextButton(onClick = {
            val send = Intent(Intent.ACTION_SEND).setType("image/jpeg")
                .putExtra(Intent.EXTRA_STREAM, photo.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, "Экспорт"))
        }) { Text("Поделиться") }
        TextButton(onClick = {
            runCatching { context.contentResolver.delete(photo.uri, null, null) }
            deleted()
        }) { Text("Удалить") }
    }
}
