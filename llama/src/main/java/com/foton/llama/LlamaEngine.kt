package com.foton.llama

import org.json.JSONObject
import java.io.Closeable
import java.io.File

data class LlamaParams(
    val nCtx: Int = 4096,
    val threads: Int = 4,
    val threadsBatch: Int = 8,
    val batch: Int = 512,
)

enum class PrefixSource { COMPUTED, FILE, MEMORY }

/** Тайминги одного вызова generate (и системного промпта). */
data class GenStats(
    val promptTokens: Int,
    val promptMs: Double,
    val genTokens: Int,
    val genMs: Double,
    val prefixTokens: Int,
    val prefixMs: Double,
) {
    val tokensPerSecond: Double get() = if (genMs > 0) genTokens * 1000.0 / genMs else 0.0
}

data class Generation(val text: String, val stats: GenStats)

/**
 * Языковая модель через llama.cpp. Не потокобезопасна: все вызовы, кроме [abort], — из одного потока.
 */
class LlamaEngine private constructor(@Volatile private var handle: Long) : Closeable {

    val isOpen: Boolean get() = handle != 0L

    /**
     * Системный промпт кладётся в KV-кэш один раз. [cacheFile] — сохранённое состояние на диске:
     * при следующем запуске промпт не пересчитывается (секунды вместо десятков секунд).
     */
    fun setPrefix(text: String, cacheFile: File?): PrefixSource {
        val rc = LlamaNative.nativeSetPrefix(requireHandle(), text, cacheFile?.absolutePath)
        return when (rc) {
            0 -> PrefixSource.COMPUTED
            1 -> PrefixSource.FILE
            2 -> PrefixSource.MEMORY
            -10 -> throw InterruptedException("Прервано")
            else -> error("Системный промпт не принят моделью (код $rc)")
        }
    }

    fun generate(suffix: String, maxTokens: Int, stops: List<String> = emptyList()): Generation {
        val h = requireHandle()
        val text = LlamaNative.nativeGenerate(h, suffix, maxTokens, stops.toTypedArray())
            ?: error("Модель не смогла обработать запрос")
        return Generation(text, stats())
    }

    fun tokenCount(text: String): Int = LlamaNative.nativeTokenCount(requireHandle(), text)

    fun stats(): GenStats {
        val json = LlamaNative.nativeStats(requireHandle()) ?: "{}"
        val o = JSONObject(json)
        return GenStats(
            promptTokens = o.optInt("promptTokens"),
            promptMs = o.optDouble("promptMs", 0.0),
            genTokens = o.optInt("genTokens"),
            genMs = o.optDouble("genMs", 0.0),
            prefixTokens = o.optInt("prefixTokens"),
            prefixMs = o.optDouble("prefixMs", 0.0),
        )
    }

    fun abort() {
        val h = handle
        if (h != 0L) LlamaNative.nativeAbort(h)
    }

    override fun close() {
        val h = handle
        handle = 0L
        if (h != 0L) LlamaNative.nativeFree(h)
    }

    private fun requireHandle(): Long = handle.also { check(it != 0L) { "Модель выгружена" } }

    companion object {
        fun load(modelPath: String, params: LlamaParams = LlamaParams()): LlamaEngine {
            val h = LlamaNative.nativeLoad(modelPath, params.nCtx, params.threads, params.threadsBatch, params.batch)
            require(h != 0L) { "Не удалось загрузить модель: $modelPath" }
            return LlamaEngine(h)
        }

        fun systemInfo(): String = LlamaNative.nativeSystemInfo()
    }
}
