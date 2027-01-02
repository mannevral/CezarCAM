package com.cezar.camera.pipeline

import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Делит строки кадра между ядрами процессора. */
object Parallel {
    private val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 7)
    private val pool = Executors.newFixedThreadPool(threads) { Thread(it, "cezar-pixels").apply { isDaemon = true } }

    fun rows(count: Int, block: (from: Int, to: Int) -> Unit) {
        val part = maxOf(1, (count + threads - 1) / threads)
        if (count <= part) return block(0, count)
        pool.invokeAll((0 until count step part).map { from -> Callable { block(from, minOf(count, from + part)) } })
            // get() передаёт исключение из потока дальше.
            .forEach { it.get() }
    }

    /** Полоса кадра: каждая часть обрабатывается отдельной копией и возвращается на место. */
    fun strip(px: IntArray, width: Int, top: Int, block: (part: IntArray, partTop: Int) -> Unit) {
        rows(px.size / width) { from, to ->
            val part = px.copyOfRange(from * width, to * width)
            block(part, top + from)
            part.copyInto(px, from * width)
        }
    }
}
