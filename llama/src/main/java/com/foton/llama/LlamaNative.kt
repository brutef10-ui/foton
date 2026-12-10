package com.foton.llama

internal object LlamaNative {
    init {
        System.loadLibrary("foton_llama")
    }

    @JvmStatic external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nThreadsBatch: Int, nBatch: Int): Long
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativeAbort(handle: Long)
    @JvmStatic external fun nativeTokenCount(handle: Long, text: String): Int
    @JvmStatic external fun nativeSetPrefix(handle: Long, text: String, cachePath: String?): Int
    @JvmStatic external fun nativeGenerate(handle: Long, suffix: String, maxTokens: Int, stops: Array<String>): String?
    @JvmStatic external fun nativeStats(handle: Long): String?
    @JvmStatic external fun nativeSystemInfo(): String
}
