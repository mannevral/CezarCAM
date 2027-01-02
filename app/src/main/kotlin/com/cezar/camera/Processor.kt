package com.cezar.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cezar.camera.ai.*
import com.cezar.camera.core.CaptureMode
import com.cezar.camera.core.Captured
import com.cezar.camera.core.PhotoStore
import com.cezar.camera.pipeline.*
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/** Очередь обработки в фоне: по одному снимку, чтобы не удваивать расход памяти. */
class Processor(private val context: Context, private val settings: AppSettings) {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "cezar-ai") }
    private val main = android.os.Handler(context.mainLooper)
    private val generation = AtomicInteger()
    private var queued = 0

    var status by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set

    private class Cancelled : RuntimeException()

    private fun report(text: String) = main.post { status = text }

    fun cancel() {
        generation.incrementAndGet()
        status = "Отмена…"
    }

    fun submit(shot: Captured) {
        val needed = settings.aiEnabled || shot.jpegs.size > 1 ||
            shot.mode == CaptureMode.PORTRAIT || settings.aspect != Aspect.FULL ||
            shot.digital > 1.01f || settings.filter != Filter.NONE
        if (!needed) return
        if (queued >= 2) {
            status = "Очередь занята: сохранён только оригинал"
            return
        }
        enqueue { id -> process(id, shot.name, shot.jpegs, shot.ratios, shot.mode, digital = shot.digital) }
    }

    fun reprocess(uri: Uri, name: String, profile: Profile, portrait: Boolean) = enqueue { id ->
        val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val mode = if (portrait) CaptureMode.PORTRAIT else CaptureMode.PHOTO
        process(id, name, listOf(bytes), listOf(1f), mode, profile)
    }

    private fun enqueue(job: (Int) -> Unit) {
        val id = generation.get()
        queued++
        busy = true
        main.removeCallbacks(unloadLater)
        ProcessingService.start(context)
        executor.execute {
            try {
                if (id != generation.get()) throw Cancelled()
                job(id)
            } catch (e: Cancelled) {
                report("Обработка отменена, оригинал сохранён")
            } catch (e: OutOfMemoryError) {
                unload()
                report("Не хватило памяти: уменьшите увеличение. Оригинал сохранён")
            } catch (e: Exception) {
                // После сбоя сессию ускорителя создаём заново.
                unload()
                report("Ошибка обработки: ${e.message}. Оригинал сохранён")
            } finally {
                main.post {
                    queued--
                    busy = queued > 0
                    if (!busy) {
                        ProcessingService.stop(context)
                        main.postDelayed(unloadLater, 120_000)
                    }
                }
            }
        }
    }

    /** Отмена и пауза при перегреве; вызывается между порциями работы. */
    private fun checkpoint(id: Int) {
        if (id != generation.get()) throw Cancelled()
        var waited = 0
        while (Device(context).thermal >= PowerManager.THERMAL_STATUS_CRITICAL && waited < 180) {
            report("Телефон перегрет, пауза…")
            Thread.sleep(2000)
            waited += 2
            if (id != generation.get()) throw Cancelled()
        }
    }

    private fun process(
        id: Int,
        name: String,
        jpegs: List<ByteArray>,
        ratios: List<Float>,
        mode: CaptureMode,
        profile: Profile = settings.profile,
        digital: Float = 1f,
    ) {
        val started = System.currentTimeMillis()
        val notes = mutableListOf<String>()
        var recipe = recipeFor(profile, settings.custom)
        if (!settings.aiEnabled) recipe = recipe.copy(denoiser = false, restorer = null, upscale = 1)
        else if (settings.upscaleOverride >= 0) recipe = recipe.copy(upscale = settings.upscaleOverride)
        if (Device(context).thermal >= PowerManager.THERMAL_STATUS_SEVERE && (recipe.denoiser || recipe.upscale != 1)) {
            recipe = recipe.copy(denoiser = false, upscale = 1)
            notes += "нагрев: без SCUNet и увеличения"
        }

        report("Подготовка кадров…")
        var image = if (jpegs.size > 1) merge(id, jpegs, ratios, mode, notes) else decode(jpegs[0])
        image = crop(image, settings.aspect)

        if (profile == Profile.ONLINE && settings.aiEnabled) return online(id, name, jpegs[0], image, notes, started)

        if (recipe.denoiser) {
            image = infer(id, image, Model.SCUNET, image.width, image.height, recipe.denoiseStrength, notes)
        }
        var factor = (if (recipe.upscale == 0) autoUpscale(image.width.toLong() * image.height) else recipe.upscale).toFloat()
        // После программного зума возвращаем разрешение нейросетью (не больше чем в 4 раза).
        if (settings.aiEnabled && recipe.restorer != null && digital > 1.01f) {
            factor = maxOf(factor, minOf(digital, 4f))
            notes += "зум: вырезка ×%.1f".format(digital)
        }
        var width = image.width
        var height = image.height
        if (factor > 1.01f) {
            // Ограничение по памяти: результат занимает 4 байта на пиксель.
            val device = Device(context)
            val maxPixels = minOf(100_000_000L, device.availableRam / 12)
            val wanted = width.toLong() * height * factor * factor
            val real = if (wanted > maxPixels) {
                maxOf(1f, sqrt(maxPixels.toDouble() / (width.toLong() * height)).toFloat())
            } else factor
            width = (width * real).toInt()
            height = (height * real).toInt()
            if (real < factor) notes += "увеличение ограничено памятью: ×%.1f".format(real)
        }
        val restorer = recipe.restorer
        if (restorer != null) {
            image = infer(id, image, restorer, width, height, recipe.restoreStrength, notes)
        } else if (width != image.width) {
            image = Bitmap.createScaledBitmap(image, width, height, true).also { image.recycle() }
            notes += "увеличение без нейросети (билинейное)"
        }

        val look = settings.look()
        if (!look.isNeutral) {
            report("Свет и цвет…")
            tone(id, image, look)
            notes += settings.style.title
        }
        regional(id, image, rotationOf(jpegs[0]), mode, notes)
        if (settings.clarity > 0.01f) sharpen(id, image, settings.clarity)
        val filter = settings.filter
        if (filter != Filter.NONE) {
            filtered(id, image, filter)
            notes += filter.title
        }

        report("Сохранение…")
        val output = image
        val uri = PhotoStore(context).save("${name}_AI_${System.currentTimeMillis() % 100000}.jpg", "image/jpeg") {
            check(output.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "JPEG не записан" }
        }
        val took = (System.currentTimeMillis() - started) / 1000
        copyExif(jpegs[0], uri, notes, "${output.width}×${output.height} · $took с" + notes.joinToString("") { " · $it" })
        val size = "${output.width}×${output.height}"
        output.recycle()
        val seconds = (System.currentTimeMillis() - started) / 1000
        report("Готово за $seconds с · $size" + notes.joinToString("") { " · $it" })
    }

    /** Обработка на сервере Google. Только при выбранном Online AI: снимок уходит из телефона. */
    private fun online(id: Int, name: String, source: ByteArray, image: Bitmap, notes: MutableList<String>, started: Long) {
        checkpoint(id)
        val turn = rotationOf(source)
        // Сервер не читает EXIF, поэтому отправляем уже повёрнутый кадр.
        val upright = if (turn == 0) image else Bitmap.createBitmap(
            image, 0, 0, image.width, image.height, android.graphics.Matrix().apply { postRotate(turn.toFloat()) }, true,
        )
        report("Online AI: отправка и ожидание ответа…")
        var result = Gemini.enhance(upright, settings.cloudKey, settings.cloudModel, settings.cloudSize, settings.brand.prompt)
        checkpoint(id)
        notes += "Online AI (${settings.cloudModel})"
        val filter = settings.filter
        if (filter != Filter.NONE) {
            result = result.copy(Bitmap.Config.ARGB_8888, true)
            filtered(id, result, filter)
            notes += filter.title
        }
        val output = result
        val uri = PhotoStore(context).save("${name}_AI_${System.currentTimeMillis() % 100000}.jpg", "image/jpeg") {
            check(output.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "JPEG не записан" }
        }
        val seconds = (System.currentTimeMillis() - started) / 1000
        copyExif(source, uri, notes, "${output.width}×${output.height} · $seconds с · ${notes.joinToString(" · ")}", upright = true)
        report("Готово за $seconds с · ${output.width}×${output.height} · " + notes.joinToString(" · "))
    }

    private fun decode(jpeg: ByteArray): Bitmap {
        val options = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: error("JPEG не читается")
    }

    private fun plane(jpeg: ByteArray): Align.Plane {
        val bitmap = decode(jpeg)
        val w = bitmap.width
        val h = bitmap.height
        val data = ByteArray(w * h)
        val row = IntArray(w)
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) data[y * w + x] = luma(row[x]).toByte()
        }
        bitmap.recycle()
        return Align.Plane(w, h, data)
    }

    /** Выравнивание и слияние серии полосами, чтобы не держать все кадры в памяти целиком. */
    private fun merge(
        id: Int,
        jpegs: List<ByteArray>,
        ratios: List<Float>,
        mode: CaptureMode,
        notes: MutableList<String>,
    ): Bitmap {
        report("Выравнивание ${jpegs.size} кадров…")
        val reference = plane(jpegs[0])
        val width = reference.width
        val height = reference.height
        val offsets = jpegs.mapIndexed { i, jpeg ->
            checkpoint(id)
            if (i == 0) 0 to 0 else Align.offset(reference, plane(jpeg))
        }
        val bracketed = ratios.any { it > 1.5f || it < 0.67f }
        val weights = if (bracketed) {
            Merge.fusionWeights(jpegs.map {
                val small = BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = 8 })
                val px = IntArray(small.width * small.height)
                small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
                lowRes(px, small.width, small.height).also { small.recycle() }
            }, ratios)
        } else null

        val decoders = jpegs.map { BitmapRegionDecoder.newInstance(ByteArrayInputStream(it), false)!! }
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val strip = 256
        var top = 0
        while (top < height) {
            checkpoint(id)
            report("Слияние кадров: ${top * 100 / height}%")
            val h = minOf(strip, height - top)
            val reference0 = region(decoders[0], 0, top, width, h, null)
            val strips = decoders.indices.map { i ->
                if (i == 0) reference0
                else region(decoders[i], offsets[i].first, top + offsets[i].second, width, h, reference0)
            }
            val merged = if (weights != null) Merge.fuse(strips, weights, width, top, height)
            else Merge.temporal(strips, width, h)
            result.setPixels(merged, 0, width, 0, top, width, h)
            top += h
        }
        decoders.forEach { it.recycle() }
        notes += when {
            bracketed -> "HDR: слияние ${jpegs.size} экспозиций"
            mode == CaptureMode.HDR -> "брекетинг недоступен, стек ${jpegs.size} кадров"
            else -> "стек ${jpegs.size} кадров"
        }
        return result
    }

    private fun region(
        decoder: BitmapRegionDecoder,
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        fallback: IntArray?,
    ): IntArray {
        val out = fallback?.copyOf() ?: IntArray(width * height)
        val rect = Rect(left, top, left + width, top + height)
        if (rect.intersect(0, 0, decoder.width, decoder.height)) {
            val bitmap = decoder.decodeRegion(rect, null)
            bitmap.getPixels(
                out, (rect.top - top) * width + (rect.left - left), width, 0, 0, bitmap.width, bitmap.height,
            )
            bitmap.recycle()
        }
        return out
    }

    private fun infer(
        id: Int,
        source: Bitmap,
        model: Model,
        width: Int,
        height: Int,
        strength: Float,
        notes: MutableList<String>,
    ): Bitmap {
        if (model.sizeIn(context) == null) {
            notes += "${model.title}: модели нет в APK, этап пропущен"
            return source
        }
        report("Загрузка ${model.title}…")
        val network = network(model)
        val result = run {
            val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val input = object : PixelSource {
                override val width = source.width
                override val height = source.height
                override fun read(x: Int, y: Int, w: Int, h: Int, out: IntArray) =
                    source.getPixels(out, 0, w, x, y, w, h)
            }
            var from = 0L
            val skipped = Tiler.run(
                input, width, height,
                { x, y, w, h, px -> result.setPixels(px, 0, w, x, y, w, h) },
                network, strength,
                // Тяжёлую модель не тратим на ровные участки.
                skipFlat = model == Model.DETAIL,
            ) { done, total ->
                checkpoint(id)
                if (done == 1) from = System.currentTimeMillis()
                val left = if (done < 4) "" else
                    " · ещё ~${((System.currentTimeMillis() - from) * (total - done) / (done - 1) / 1000)} с"
                report("${model.title}: ${done + 1}/$total$left")
            }
            notes += "${model.title} (${network.backend})" + if (skipped > 0) ", ровных участков пропущено: $skipped" else ""
            result
        }
        source.recycle()
        return result
    }

    /** Загрузка тяжёлой модели на ускоритель занимает десятки секунд, поэтому последняя остаётся в памяти. */
    private var loaded: Pair<String, OnnxModel>? = null

    private fun network(model: Model): OnnxModel {
        val key = "${model.name} ${settings.accelerator.name} ${settings.threads}"
        loaded?.let { if (it.first == key) return it.second }
        unload()
        return OnnxModel(context, model, settings.accelerator, settings.threads).also { loaded = key to it }
    }

    private fun unload() {
        runCatching { loaded?.second?.close() }
        loaded = null
    }

    private val unloadLater = Runnable { executor.execute { unload() } }

    private fun sharpen(id: Int, image: Bitmap, amount: Float) {
        val w = image.width
        val h = image.height
        var y = 0
        // Верхние соседние строки берём из ещё не изменённой копии предыдущей полосы.
        var above = IntArray(0)
        while (y < h) {
            checkpoint(id)
            report("Чёткость: ${y * 100 / h}%")
            val count = minOf(128, h - y)
            val below = minOf(Sharpen.MARGIN, h - y - count)
            val rows = above.size / w + count + below
            val strip = IntArray(w * rows)
            above.copyInto(strip)
            image.getPixels(strip, above.size, w, 0, y, w, count + below)
            val from = above.size / w
            val keep = minOf(Sharpen.MARGIN, count)
            above = strip.copyOfRange((from + count - keep) * w, (from + count) * w)
            image.setPixels(Sharpen.apply(strip, w, rows, from, count, amount), 0, w, 0, y, w, count)
            y += count
        }
    }

    private fun filtered(id: Int, image: Bitmap, filter: Filter) {
        val w = image.width
        val h = image.height
        var y = 0
        while (y < h) {
            checkpoint(id)
            report("${filter.title}: ${y * 100 / h}%")
            val rows = minOf(128, h - y)
            val strip = IntArray(w * rows)
            image.getPixels(strip, 0, w, 0, y, w, rows)
            Parallel.strip(strip, w, y) { part, at -> filter.apply(part, w, at, h) }
            image.setPixels(strip, 0, w, 0, y, w, rows)
            y += rows
        }
    }

    private fun tone(id: Int, image: Bitmap, look: Look) {
        val w = image.width
        val h = image.height
        val small = Bitmap.createScaledBitmap(image, maxOf(1, w / 16), maxOf(1, h / 16), true)
        val px = IntArray(small.width * small.height)
        small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
        val base = lowRes(px, small.width, small.height).blurred(5)
        var top = 0
        while (top < h) {
            checkpoint(id)
            val rows = minOf(128, h - top)
            val strip = IntArray(w * rows)
            image.getPixels(strip, 0, w, 0, top, w, rows)
            Parallel.strip(strip, w, top) { part, at -> Tone.apply(part, w, at, h, base, look) }
            image.setPixels(strip, 0, w, 0, top, w, rows)
            top += rows
        }
    }

    private fun crop(source: Bitmap, aspect: Aspect): Bitmap {
        val ratio = aspect.ratio ?: return source
        val landscape = source.width >= source.height
        val long = maxOf(source.width, source.height)
        val short = minOf(source.width, source.height)
        val newLong = minOf(long, (short * ratio).toInt())
        val newShort = minOf(short, (newLong / ratio).toInt())
        val w = if (landscape) newLong else newShort
        val h = if (landscape) newShort else newLong
        if (w == source.width && h == source.height) return source
        val part = Bitmap.createBitmap(source, (source.width - w) / 2, (source.height - h) / 2, w, h)
        val copy = part.copy(Bitmap.Config.ARGB_8888, true)
        source.recycle()
        if (part !== source) part.recycle()
        return copy
    }

    private fun rotationOf(jpeg: ByteArray): Int =
        when (ExifInterface(ByteArrayInputStream(jpeg)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }

    /** Этап по областям кадра: люди, лица, небо, растения, блики. */
    private fun regional(id: Int, image: Bitmap, rotation: Int, mode: CaptureMode, notes: MutableList<String>) {
        val portrait = mode == CaptureMode.PORTRAIT
        val semantic = settings.aiEnabled && settings.semantic
        val faceStage = settings.aiEnabled && settings.faces
        val glare = if (settings.aiEnabled) settings.glare else 0f
        if (!portrait && !semantic && !faceStage && glare < 0.01f) return
        report("Анализ сцены…")
        checkpoint(id)
        val longSide = 640
        val scale = longSide.toFloat() / maxOf(image.width, image.height)
        val small = Bitmap.createScaledBitmap(image, (image.width * scale).toInt(), (image.height * scale).toInt(), true)
        val px = IntArray(small.width * small.height)
        small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
        val colors = Small.of(px, small.width, small.height)
        val luminance = colors.luma()
        val vision = Vision(context)
        val hasFaces = faceStage && Sessions.has(context, "yunet.onnx")
        if (faceStage && !hasFaces) notes += "лица: модели нет в APK"
        val faces = if (hasFaces) vision.faces(small, rotation) else emptyList()
        val lifts = faces.map { face ->
            var sum = 0f
            for (j in 1..5) for (i in 1..5) {
                sum += luminance.sample(face.x + face.w * i / 6f, face.y + face.h * j / 6f)
            }
            // Светлее делаем только тёмные лица.
            ((0.5f - sum / 25f) * 0.8f).coerceIn(0f, 0.3f)
        }
        if (hasFaces) notes += "лиц: ${faces.size} (YuNet)"

        var person: Gray? = null
        var background: Small? = null
        if (portrait && !Sessions.has(context, "pphumanseg.onnx")) {
            notes += "портрет: модели нет в APK"
        } else if (portrait) {
            val mask = vision.person(small, rotation)
            val refined = guided(
                Gray(small.width, small.height, FloatArray(px.size) {
                    mask.sample((it % small.width + 0.5f) / small.width, (it / small.width + 0.5f) / small.height)
                }),
                luminance, 8,
            )
            if (refined.data.count { it > 0.5f } < refined.data.size / 50) {
                notes += "портрет: человек не найден, фон не размыт"
            } else {
                person = refined
                val radius = (1 + settings.blur * 9).toInt()
                background = backgroundBlur(colors, refined, radius)
                notes += "портрет (PP-HumanSeg)"
            }
        }
        val top = when (rotation) {
            90 -> Side.LEFT
            180 -> Side.BOTTOM
            270 -> Side.RIGHT
            else -> Side.TOP
        }
        val regions = Regions(
            sky = if (semantic) ColorMasks.sky(colors, top) else null,
            vegetation = if (semantic) ColorMasks.vegetation(colors) else null,
            faces = faces,
            faceLift = lifts,
            glare = glare,
            base = if (glare > 0.01f) luminance.blurred(8) else null,
            person = person,
            background = background,
        )
        small.recycle()
        if (semantic) notes += "небо и растения по цвету"
        if (isIdle(regions)) return
        val w = image.width
        val h = image.height
        var y = 0
        while (y < h) {
            checkpoint(id)
            report("Обработка областей: ${y * 100 / h}%")
            val rows = minOf(128, h - y)
            val strip = IntArray(w * rows)
            image.getPixels(strip, 0, w, 0, y, w, rows)
            Parallel.strip(strip, w, y) { part, at -> Regional.apply(part, w, at, h, regions) }
            image.setPixels(strip, 0, w, 0, y, w, rows)
            y += rows
        }
    }

    private fun copyExif(source: ByteArray, target: Uri, notes: MutableList<String>, summary: String, upright: Boolean = false) {
        try {
            val from = ExifInterface(ByteArrayInputStream(source))
            context.contentResolver.openFileDescriptor(target, "rw")!!.use { fd ->
                val to = ExifInterface(fd.fileDescriptor)
                EXIF_TAGS.forEach { tag -> from.getAttribute(tag)?.let { to.setAttribute(tag, it) } }
                if (upright) to.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                to.setAttribute(ExifInterface.TAG_SOFTWARE, "cezarcam")
                // Что именно сделано со снимком; галерея показывает это в сведениях.
                to.setAttribute(ExifInterface.TAG_USER_COMMENT, summary)
                to.saveAttributes()
            }
        } catch (e: Exception) {
            notes += "EXIF не перенесён"
        }
    }
}

val EXIF_TAGS = listOf(
    ExifInterface.TAG_ORIENTATION,
    ExifInterface.TAG_DATETIME,
    ExifInterface.TAG_MAKE,
    ExifInterface.TAG_MODEL,
    ExifInterface.TAG_EXPOSURE_TIME,
    ExifInterface.TAG_F_NUMBER,
    ExifInterface.TAG_ISO_SPEED_RATINGS,
    ExifInterface.TAG_FOCAL_LENGTH,
)
