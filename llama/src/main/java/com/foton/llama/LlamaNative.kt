package com.foton.llama

/** Текст ответа по мере генерации (вызывается из потока модели). */
fun interface TextListener {
    fun onText(text: String)
}

/** Прогресс долгих шагов. stage: 0 — загрузка модели, 1 — системная часть, 2 — она же у черновика, 3 — загрузка черновика. */
fun interface ProgressListener {
    fun onProgress(stage: Int, done: Int, total: Int)
}

internal object LlamaNative {
    init {
        System.loadLibrary("foton_llama")
    }

    @JvmStatic external fun nativeLoad(
        path: String, nCtx: Int, nThreads: Int, nThreadsBatch: Int, nBatch: Int, listener: ProgressListener?,
    ): Long
    @JvmStatic external fun nativeLoadDraft(handle: Long, path: String, nThreads: Int, draftK: Int, listener: ProgressListener?): Boolean
    @JvmStatic external fun nativeFreeDraft(handle: Long)
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativeAbort(handle: Long)
    @JvmStatic external fun nativeTokenCount(handle: Long, text: String): Int
    @JvmStatic external fun nativeSetPrefix(handle: Long, text: String, cachePath: String?, listener: ProgressListener?): Int
    @JvmStatic external fun nativeGenerate(
        handle: Long, suffix: String, maxTokens: Int, stops: Array<String>, listener: TextListener?, banned: IntArray?,
    ): String?
    @JvmStatic external fun nativeTokenize(handle: Long, text: String): IntArray?
    @JvmStatic external fun nativeStats(handle: Long): String?
    @JvmStatic external fun nativeSystemInfo(): String
}
