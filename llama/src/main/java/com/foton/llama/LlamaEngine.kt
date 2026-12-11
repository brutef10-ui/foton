package com.foton.llama

import org.json.JSONObject
import java.io.Closeable
import java.io.File

data class LlamaParams(
    val nCtx: Int = 6144,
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
    /** Спекулятивное декодирование: сколько токенов предложил черновик и сколько принято. */
    val drafted: Int = 0,
    val accepted: Int = 0,
    val draftActive: Boolean = false,
) {
    val tokensPerSecond: Double get() = if (genMs > 0) genTokens * 1000.0 / genMs else 0.0
    val acceptance: Double get() = if (drafted > 0) accepted.toDouble() / drafted else 0.0
}

data class Generation(val text: String, val stats: GenStats)

/**
 * Языковая модель через llama.cpp. Не потокобезопасна: все вызовы, кроме [abort], — из одного потока.
 */
class LlamaEngine private constructor(@Volatile private var handle: Long) : Closeable {

    val isOpen: Boolean get() = handle != 0L

    /**
     * Системная часть кладётся в KV-кэш один раз. [cacheFile] — сохранённое состояние на диске:
     * при следующем запуске она не пересчитывается (секунды вместо десятков секунд). Если в кэше уже
     * лежит начало этого текста (например, та же системная часть без правил), считается только хвост.
     */
    fun setPrefix(text: String, cacheFile: File?, progress: ProgressListener? = null): PrefixSource {
        val rc = LlamaNative.nativeSetPrefix(requireHandle(), text, cacheFile?.absolutePath, progress)
        return when (rc) {
            0 -> PrefixSource.COMPUTED
            1 -> PrefixSource.FILE
            2 -> PrefixSource.MEMORY
            -10 -> throw InterruptedException("Прервано")
            else -> error("Системный промпт не принят моделью (код $rc)")
        }
    }

    /**
     * Ответ на suffix (всё после системной части). [banned] — токены, которые модель не может выбрать. Общее начало с прошлым запросом не пересчитывается,
     * поэтому длинный разговор не замедляет каждый ответ. [listener] получает текст по ходу генерации.
     */
    fun generate(
        suffix: String,
        maxTokens: Int,
        stops: List<String> = emptyList(),
        listener: TextListener? = null,
        banned: IntArray? = null,
    ): Generation {
        val h = requireHandle()
        val text = LlamaNative.nativeGenerate(h, suffix, maxTokens, stops.toTypedArray(), listener, banned)
            ?: error("Модель не смогла обработать запрос")
        return Generation(text, stats())
    }

    /**
     * Модель-черновик (та же семья, маленькая): ускоряет ответ, не меняя его.
     * @return false — не загрузилась или словарь не совпадает с основной моделью.
     */
    fun loadDraft(path: String, threads: Int, draftK: Int = 5, progress: ProgressListener? = null): Boolean =
        LlamaNative.nativeLoadDraft(requireHandle(), path, threads, draftK, progress)

    fun freeDraft() {
        val h = handle
        if (h != 0L) LlamaNative.nativeFreeDraft(h)
    }

    fun tokenize(text: String): IntArray = LlamaNative.nativeTokenize(requireHandle(), text) ?: IntArray(0)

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
            drafted = o.optInt("drafted"),
            accepted = o.optInt("accepted"),
            draftActive = o.optBoolean("draft"),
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
        fun load(modelPath: String, params: LlamaParams = LlamaParams(), progress: ProgressListener? = null): LlamaEngine {
            val h = LlamaNative.nativeLoad(modelPath, params.nCtx, params.threads, params.threadsBatch, params.batch, progress)
            require(h != 0L) { "Не удалось загрузить модель: $modelPath" }
            return LlamaEngine(h)
        }

        fun systemInfo(): String = LlamaNative.nativeSystemInfo()
    }
}
