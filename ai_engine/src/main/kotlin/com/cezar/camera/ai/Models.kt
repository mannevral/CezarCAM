package com.cezar.camera.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.Build
import android.system.Os
import com.cezar.camera.pipeline.TileModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class Model(
    val file: String,
    val title: String,
    val task: String,
    val license: String,
    val scale: Int,
    val tile: Int,
    val pad: Int,
    val ram: String,
) {
    GENERAL_WDN(
        "realesr-general-wdn-x4v3.onnx", "Real-ESRGAN general WDN x4v3",
        "мягкое восстановление, больше зерна и фактуры", "BSD-3-Clause", 4, 192, 24, "≈0,3 ГБ",
    ),
    GENERAL(
        "realesr-general-x4v3.onnx", "Real-ESRGAN general x4v3",
        "восстановление деталей, шумоподавление, увеличение", "BSD-3-Clause", 4, 192, 24, "≈0,3 ГБ",
    ),
    DETAIL(
        "realesrgan-x2plus.onnx", "Real-ESRGAN x2plus (детали)",
        "дорисовывает фактуру: волосы, ткань, листья (тяжёлая)", "BSD-3-Clause", 2, 192, 16, "≈1 ГБ",
    ),
    SCUNET(
        "scunet-real-psnr.onnx", "SCUNet color real PSNR",
        "сильное шумоподавление (тяжёлая, очень медленная)", "Apache-2.0", 1, 256, 32, "≈1,5 ГБ",
    );

    /** Размер в байтах или null, если модель не вошла в APK. */
    fun sizeIn(context: Context): Long? = runCatching {
        context.assets.openFd("models/$file").use { it.length }
    }.getOrNull()
}

enum class Accelerator(val title: String) {
    AUTO("Авто: NPU → GPU → CPU"),
    QNN_NPU("NPU Snapdragon (QNN HTP)"),
    QNN_GPU("GPU Snapdragon (QNN Adreno)"),
    CPU("CPU"),
    XNNPACK("CPU + XNNPACK"),
    NNAPI("NNAPI"),
}

object Sessions {
    val env: OrtEnvironment get() = OrtEnvironment.getEnvironment()

    val isQualcomm: Boolean
        get() = Build.VERSION.SDK_INT >= 31 &&
            (Build.SOC_MANUFACTURER.equals("QTI", true) || Build.SOC_MANUFACTURER.contains("Qualcomm", true))

    fun has(context: Context, name: String): Boolean =
        runCatching { context.assets.openFd("models/$name").close() }.isSuccess

    private fun unpack(context: Context, name: String): File {
        val file = File(context.filesDir, name)
        val size = context.assets.openFd("models/$name").use { it.length }
        if (file.length() != size) {
            val part = File(context.filesDir, "$name.part")
            context.assets.open("models/$name").use { input -> part.outputStream().use { input.copyTo(it) } }
            check(part.renameTo(file)) { "Не удалось распаковать модель" }
        }
        return file
    }

    private fun options(a: Accelerator, threads: Int, dims: Map<String, Long>, strict: Boolean) =
        OrtSession.SessionOptions().apply {
            val n = if (threads > 0) threads else (Runtime.getRuntime().availableProcessors() - 2).coerceIn(1, 6)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            // QNN требует фиксированных размеров.
            dims.forEach { (name, value) -> setSymbolicDimensionValue(name, value) }
            // Строгий режим: если хоть одна операция ушла бы на CPU, сессия не создаётся.
            if (strict) addConfigEntry("session.disable_cpu_ep_fallback", "1")
            setIntraOpNumThreads(if (a == Accelerator.XNNPACK) 1 else n)
            when (a) {
                Accelerator.XNNPACK -> addXnnpack(mapOf("intra_op_num_threads" to n.toString()))
                Accelerator.NNAPI -> addNnapi()
                Accelerator.QNN_NPU -> addQnn(mapOf("backend_path" to "libQnnHtp.so", "htp_performance_mode" to "burst"))
                Accelerator.QNN_GPU -> addQnn(mapOf("backend_path" to "libQnnGpu.so"))
                else -> Unit
            }
        }

    /** Возвращает сессию и честное описание того, что удалось подключить. */
    fun open(
        context: Context,
        name: String,
        requested: Accelerator,
        threads: Int,
        dims: Map<String, Long>,
    ): Pair<OrtSession, String> {
        val file = unpack(context, name)
        // Нужно драйверу DSP, чтобы найти свои библиотеки внутри приложения.
        runCatching { Os.setenv("ADSP_LIBRARY_PATH", context.applicationInfo.nativeLibraryDir, true) }
        // Граф SCUNet сложный: драйверы QNN на нём не проверены, в «Авто» не рискуем.
        val wanted = when (if (requested == Accelerator.AUTO && name.startsWith("scunet")) Accelerator.CPU else requested) {
            Accelerator.AUTO -> if (isQualcomm) listOf(Accelerator.QNN_NPU, Accelerator.QNN_GPU) else emptyList()
            Accelerator.CPU -> emptyList()
            else -> listOf(requested)
        }
        for (a in wanted) {
            val qnn = a == Accelerator.QNN_NPU || a == Accelerator.QNN_GPU
            if (qnn) {
                runCatching { env.createSession(file.path, options(a, threads, dims, strict = true)) }
                    .onSuccess { return it to "${a.title}: весь граф" }
            }
            runCatching { env.createSession(file.path, options(a, threads, dims, strict = false)) }
                .onSuccess { return it to "${a.title}: часть операций может идти на CPU" }
        }
        val note = if (wanted.isEmpty()) "CPU" else "CPU (ускоритель не запустился)"
        return env.createSession(file.path, options(Accelerator.CPU, threads, dims, strict = false)) to note
    }
}

class OnnxModel(
    private val context: Context,
    val model: Model,
    requested: Accelerator,
    private val threads: Int = 0,
) : TileModel, AutoCloseable {
    override val tile = model.tile
    override val pad = model.pad
    override val scale = model.scale

    private val dims =
        if (model == Model.SCUNET) emptyMap() else mapOf("h" to model.tile.toLong(), "w" to model.tile.toLong())
    private var session: OrtSession

    /** Что реально подключено. */
    var backend: String
        private set

    init {
        check(model.sizeIn(context) != null) { "Модели ${model.title} нет в APK" }
        val opened = Sessions.open(context, model.file, requested, threads, dims)
        session = opened.first
        backend = opened.second
    }

    override fun run(input: FloatArray): FloatArray = try {
        infer(input)
    } catch (e: Exception) {
        if (backend.startsWith("CPU")) throw e
        // Драйвер может отказать уже во время работы: продолжаем на CPU.
        session.close()
        session = Sessions.open(context, model.file, Accelerator.CPU, threads, dims).first
        backend = "CPU (ускоритель отказал во время работы)"
        infer(input)
    }

    private fun infer(input: FloatArray): FloatArray {
        val buffer = ByteBuffer.allocateDirect(input.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(input).rewind()
        val shape = longArrayOf(1, 3, tile.toLong(), tile.toLong())
        OnnxTensor.createTensor(Sessions.env, buffer, shape).use { tensor ->
            session.run(mapOf("input" to tensor)).use { result ->
                val out = (result.get(0) as OnnxTensor).floatBuffer
                return FloatArray(out.remaining()).also { out.get(it) }
            }
        }
    }

    override fun close() = session.close()
}
