package com.foton.assistant.llm

import android.os.SystemClock
import android.util.Log
import com.foton.llama.Generation
import com.foton.llama.LlamaEngine
import com.foton.llama.LlamaParams
import com.foton.llama.PrefixSource
import com.foton.llama.TextListener
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Итог загрузки: сколько заняло и откуда взята системная часть. */
data class LlmLoadInfo(
    val loadMs: Long,
    val prefixSource: PrefixSource,
    val prefixMs: Long,
    val prefixTokens: Int,
    val reused: Boolean,
)

/**
 * Qwen в отдельном потоке. Загрузка при активации, выгрузка при сне.
 * Системная часть (инструменты) и она же вместе с правилами/фактами сохраняются на диск отдельно:
 * поменял правила — пересчитывается только их блок, а не весь промпт.
 */
class LlmService(private val cacheDir: File) {
    private val dispatcher: CoroutineDispatcher =
        Executors.newSingleThreadExecutor { r -> Thread(r, "foton-llm") }.asCoroutineDispatcher()

    @Volatile private var engine: LlamaEngine? = null
    private var loadedKey: String? = null
    private var prefixKey: String? = null
    private var draftKey: String? = null

    /** Ускоритель загружен и совместим с основной моделью. */
    @Volatile var draftActive: Boolean = false
        private set

    val isLoaded: Boolean get() = engine != null
    @Volatile var nCtx: Int = LlamaParams().nCtx
        private set
    @Volatile var prefixTokens: Int = 0
        private set

    suspend fun ensureLoaded(
        modelFile: File,
        params: LlamaParams,
        staticPrefix: String,
        block: String,
        draftFile: File? = null,
    ): LlmLoadInfo =
        withContext(dispatcher) {
            val key = "${modelFile.absolutePath}|${modelFile.length()}|$params"
            var e = engine
            var loadMs = 0L
            var reused = true
            if (e == null || loadedKey != key) {
                e?.close()
                engine = null
                prefixKey = null
                draftKey = null
                draftActive = false
                require(modelFile.exists()) { "Нет файла модели ${modelFile.name}" }
                val t0 = SystemClock.elapsedRealtime()
                e = LlamaEngine.load(modelFile.absolutePath, params)
                engine = e
                loadedKey = key
                nCtx = params.nCtx
                loadMs = SystemClock.elapsedRealtime() - t0
                reused = false
                Log.i(TAG, "qwen loaded in $loadMs ms; ${LlamaEngine.systemInfo()}")
            }
            // Черновик: подключить, сменить или убрать. После смены системная часть ляжет и в его кэш.
            val dKey = draftFile?.let { "${it.absolutePath}|${it.length()}" }
            if (dKey != draftKey) {
                e.freeDraft()
                draftActive = draftFile != null && e.loadDraft(draftFile.absolutePath, params.threads)
                draftKey = dKey
                prefixKey = null
                Log.i(TAG, "draft: ${if (draftActive) "on" else "off"}")
            }
            val full = staticPrefix + block
            val staticFile = cacheFile(key, staticPrefix)
            val fullFile = cacheFile(key, full)
            val pKey = fullFile.name
            val t1 = SystemClock.elapsedRealtime()
            val source = when {
                prefixKey == pKey -> PrefixSource.MEMORY
                block.isEmpty() -> e.setPrefix(staticPrefix, staticFile)
                fullFile.exists() -> e.setPrefix(full, fullFile)
                else -> {
                    // Сначала неизменная часть (с диска или считаем), затем только хвост с правилами.
                    e.setPrefix(staticPrefix, staticFile)
                    e.setPrefix(full, fullFile)
                    PrefixSource.COMPUTED
                }
            }
            prefixKey = pKey
            // Оставить только нужные файлы (у черновика — свои, с суффиксом .draft).
            cacheDir.listFiles()
                ?.filter { f -> f.name.startsWith("prefix-") && !f.name.startsWith(staticFile.name) && !f.name.startsWith(fullFile.name) }
                ?.forEach { it.delete() }
            val prefixMs = SystemClock.elapsedRealtime() - t1
            prefixTokens = e.stats().prefixTokens
            Log.i(TAG, "prefix $prefixTokens tok from $source in $prefixMs ms")
            LlmLoadInfo(loadMs, source, prefixMs, prefixTokens, reused)
        }

    suspend fun generate(suffix: String, maxTokens: Int, stops: List<String>, listener: TextListener? = null): Generation =
        withContext(dispatcher) {
            val e = engine ?: error("Языковая модель не загружена")
            e.generate(suffix, maxTokens, stops, listener)
        }

    suspend fun tokenCount(text: String): Int = withContext(dispatcher) {
        engine?.tokenCount(text) ?: (text.length / 3)
    }

    fun abort() {
        engine?.abort()
    }

    suspend fun unload() = withContext(dispatcher) {
        engine?.close()
        engine = null
        loadedKey = null
        prefixKey = null
        draftKey = null
        draftActive = false
    }

    /** Удалить сохранённые системные части (пересчитаются при следующей загрузке). */
    fun clearCache() {
        cacheDir.listFiles()?.forEach { it.delete() }
        prefixKey = null
    }

    private fun cacheFile(key: String, text: String): File =
        File(cacheDir, "prefix-${hash("$key|${QwenPrompt.VERSION}|$text")}.bin")

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "FotonLlm"
    }
}
