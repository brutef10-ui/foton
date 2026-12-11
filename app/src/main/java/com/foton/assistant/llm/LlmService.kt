package com.foton.assistant.llm

import android.os.SystemClock
import android.util.Log
import com.foton.llama.Generation
import com.foton.llama.LlamaEngine
import com.foton.llama.LlamaParams
import com.foton.llama.PrefixSource
import com.foton.llama.ProgressListener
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
    val draftMs: Long = 0,
    val draftActive: Boolean = false,
) {
    /** Коротко для ленты: что и сколько заняло. */
    fun describe(): String = buildString {
        if (!reused) append("модель ${loadMs / 1000.0} с")
        if (draftMs > 0) append(if (isEmpty()) "" else ", ").append("ускоритель ${draftMs / 1000.0} с")
        val src = when (prefixSource) {
            PrefixSource.COMPUTED -> "посчитана"
            PrefixSource.FILE -> "с диска"
            PrefixSource.MEMORY -> "в памяти"
        }
        if (prefixSource != PrefixSource.MEMORY || isNotEmpty()) {
            append(if (isEmpty()) "" else ", ").append("инструкция $prefixTokens ток $src за ${prefixMs / 1000.0} с")
        }
    }
}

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
    /** Токены <think>/</think>: в обычном режиме запрещены, чтобы модель не начинала скрытое размышление. */
    private var thinkTokens: IntArray? = null

    suspend fun ensureLoaded(
        modelFile: File,
        params: LlamaParams,
        staticPrefix: String,
        block: String,
        draftFile: File? = null,
        onProgress: ((String) -> Unit)? = null,
    ): LlmLoadInfo =
        withContext(dispatcher) {
            val progress = onProgress?.let { cb ->
                ProgressListener { stage, done, total ->
                    val pct = if (total > 0) done * 100 / total else 0
                    cb(
                        when (stage) {
                            0 -> "Загружаю модель… $pct%"
                            1 -> "Готовлю инструкцию… $pct% (один раз, потом с диска)"
                            2 -> "Готовлю ускоритель… $pct%"
                            else -> "Загружаю ускоритель… $pct%"
                        },
                    )
                }
            }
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
                e = LlamaEngine.load(modelFile.absolutePath, params, progress)
                engine = e
                loadedKey = key
                nCtx = params.nCtx
                loadMs = SystemClock.elapsedRealtime() - t0
                reused = false
                thinkTokens = listOf("<think>", "</think>").map { e.tokenize(it) }
                    .filter { it.size == 1 }.map { it[0] }.toIntArray().takeIf { it.isNotEmpty() }
                Log.i(TAG, "qwen loaded in $loadMs ms; ${LlamaEngine.systemInfo()}")
            }
            // Черновик: подключить, сменить или убрать. После смены системная часть ляжет и в его кэш.
            val dKey = draftFile?.let { "${it.absolutePath}|${it.length()}" }
            var draftMs = 0L
            if (dKey != draftKey) {
                e.freeDraft()
                val td = SystemClock.elapsedRealtime()
                draftActive = draftFile != null && e.loadDraft(draftFile.absolutePath, params.threads, progress = progress)
                if (draftFile != null) draftMs = SystemClock.elapsedRealtime() - td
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
                block.isEmpty() -> e.setPrefix(staticPrefix, staticFile, progress)
                fullFile.exists() -> e.setPrefix(full, fullFile, progress)
                else -> {
                    // Сначала неизменная часть (с диска или считаем), затем только хвост с правилами.
                    val first = e.setPrefix(staticPrefix, staticFile, progress)
                    e.setPrefix(full, fullFile, progress)
                    if (first == PrefixSource.FILE) PrefixSource.FILE else PrefixSource.COMPUTED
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
            LlmLoadInfo(loadMs, source, prefixMs, prefixTokens, reused, draftMs, draftActive)
        }

    /** [allowThink] = false — модель не может открыть блок размышлений (быстрый ответ). */
    suspend fun generate(
        suffix: String,
        maxTokens: Int,
        stops: List<String>,
        listener: TextListener? = null,
        allowThink: Boolean = false,
    ): Generation =
        withContext(dispatcher) {
            val e = engine ?: error("Языковая модель не загружена")
            e.generate(suffix, maxTokens, stops, listener, if (allowThink) null else thinkTokens)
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
