package com.foton.assistant.llm

import android.os.SystemClock
import android.util.Log
import com.foton.llama.Generation
import com.foton.llama.LlamaEngine
import com.foton.llama.LlamaParams
import com.foton.llama.PrefixSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Итог загрузки: сколько заняло и откуда взят системный промпт. */
data class LlmLoadInfo(
    val loadMs: Long,
    val prefixSource: PrefixSource,
    val prefixMs: Long,
    val prefixTokens: Int,
    val reused: Boolean,
)

/**
 * Qwen в отдельном потоке. Загрузка при активации, выгрузка при сне. Системный промпт
 * считается один раз и сохраняется на диск: следующие активации читают готовый KV-кэш.
 */
class LlmService(private val cacheDir: File) {
    private val dispatcher: CoroutineDispatcher =
        Executors.newSingleThreadExecutor { r -> Thread(r, "foton-llm") }.asCoroutineDispatcher()

    @Volatile private var engine: LlamaEngine? = null
    private var loadedKey: String? = null
    private var prefixKey: String? = null

    val isLoaded: Boolean get() = engine != null

    suspend fun ensureLoaded(modelFile: File, params: LlamaParams, prefix: String): LlmLoadInfo = withContext(dispatcher) {
        val key = "${modelFile.absolutePath}|${modelFile.length()}|${params}"
        var e = engine
        var loadMs = 0L
        var reused = true
        if (e == null || loadedKey != key) {
            e?.close()
            engine = null
            prefixKey = null
            require(modelFile.exists()) { "Нет файла модели ${modelFile.name}" }
            val t0 = SystemClock.elapsedRealtime()
            e = LlamaEngine.load(modelFile.absolutePath, params)
            engine = e
            loadedKey = key
            loadMs = SystemClock.elapsedRealtime() - t0
            reused = false
            Log.i(TAG, "qwen loaded in $loadMs ms; ${LlamaEngine.systemInfo()}")
        }
        val pKey = hash("$key|${QwenPrompt.VERSION}|$prefix")
        val t1 = SystemClock.elapsedRealtime()
        val file = File(cacheDir, "prefix-$pKey.bin")
        val source = if (prefixKey == pKey) PrefixSource.MEMORY else e.setPrefix(prefix, file)
        prefixKey = pKey
        if (source == PrefixSource.COMPUTED) {
            cacheDir.listFiles()?.filter { it.name.startsWith("prefix-") && it != file }?.forEach { it.delete() }
        }
        val prefixMs = SystemClock.elapsedRealtime() - t1
        val st = e.stats()
        Log.i(TAG, "prefix ${st.prefixTokens} tok from $source in $prefixMs ms")
        LlmLoadInfo(loadMs, source, prefixMs, st.prefixTokens, reused)
    }

    suspend fun generate(suffix: String, maxTokens: Int, stops: List<String>): Generation = withContext(dispatcher) {
        val e = engine ?: error("Языковая модель не загружена")
        e.generate(suffix, maxTokens, stops)
    }

    suspend fun tokenCount(text: String): Int = withContext(dispatcher) {
        engine?.tokenCount(text) ?: -1
    }

    fun abort() {
        engine?.abort()
    }

    suspend fun unload() = withContext(dispatcher) {
        engine?.close()
        engine = null
        loadedKey = null
        prefixKey = null
    }

    /** Удалить сохранённый системный промпт (после смены модели или настроек он и так не подойдёт). */
    fun clearCache() {
        cacheDir.listFiles()?.forEach { it.delete() }
    }

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "FotonLlm"
    }
}

