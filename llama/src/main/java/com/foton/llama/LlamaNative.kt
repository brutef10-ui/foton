package com.foton.llama

/** Текст ответа по мере генерации (вызывается из потока модели). */
fun interface TextListener {
    fun onText(text: String)
}

internal object LlamaNative {
    init {
        System.loadLibrary("foton_llama")
    }

    @JvmStatic external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nThreadsBatch: Int, nBatch: Int): Long
    @JvmStatic external fun nativeLoadDraft(handle: Long, path: String, nThreads: Int, draftK: Int): Boolean
    @JvmStatic external fun nativeFreeDraft(handle: Long)
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativeAbort(handle: Long)
    @JvmStatic external fun nativeTokenCount(handle: Long, text: String): Int
    @JvmStatic external fun nativeSetPrefix(handle: Long, text: String, cachePath: String?): Int
    @JvmStatic external fun nativeGenerate(handle: Long, suffix: String, maxTokens: Int, stops: Array<String>, listener: TextListener?): String?
    @JvmStatic external fun nativeStats(handle: Long): String?
    @JvmStatic external fun nativeSystemInfo(): String
}
