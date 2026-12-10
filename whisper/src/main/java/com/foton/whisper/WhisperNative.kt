package com.foton.whisper

internal object WhisperNative {
    init {
        System.loadLibrary("foton_whisper")
    }

    @JvmStatic external fun nativeInit(modelPath: String, flashAttn: Boolean): Long
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativeAbort(handle: Long)
    @JvmStatic external fun nativeLastNoSpeechProb(handle: Long): Float
    @JvmStatic external fun nativeTranscribe(
        handle: Long,
        samples: FloatArray,
        language: String,
        threads: Int,
        audioCtx: Int,
        initialPrompt: String?,
    ): String?
    @JvmStatic external fun nativeSystemInfo(): String
}
