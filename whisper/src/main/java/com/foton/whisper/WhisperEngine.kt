package com.foton.whisper

import java.io.Closeable

/** Результат распознавания: текст и вероятность того, что речи не было. */
data class Transcript(val text: String, val noSpeechProb: Float)

/**
 * Обёртка над контекстом whisper.cpp. Не потокобезопасна: все вызовы transcribe/close
 * должны идти из одного потока. abort() можно звать из любого.
 */
class WhisperEngine private constructor(@Volatile private var handle: Long) : Closeable {

    val isOpen: Boolean get() = handle != 0L

    fun transcribe(
        samples: FloatArray,
        language: String = "ru",
        threads: Int = 4,
        audioCtx: Int = 0,
        initialPrompt: String? = null,
    ): Transcript? {
        val h = handle
        check(h != 0L) { "Whisper закрыт" }
        val text = WhisperNative.nativeTranscribe(h, samples, language, threads, audioCtx, initialPrompt) ?: return null
        return Transcript(text.trim(), WhisperNative.nativeLastNoSpeechProb(h))
    }

    fun abort() {
        val h = handle
        if (h != 0L) WhisperNative.nativeAbort(h)
    }

    override fun close() {
        val h = handle
        handle = 0L
        if (h != 0L) WhisperNative.nativeFree(h)
    }

    companion object {
        const val SAMPLE_RATE = 16_000

        /** Загружает модель ggml. Бросает исключение, если файл не подошёл. */
        fun load(modelPath: String, flashAttn: Boolean = true): WhisperEngine {
            val h = WhisperNative.nativeInit(modelPath, flashAttn)
            require(h != 0L) { "Не удалось загрузить модель Whisper: $modelPath" }
            return WhisperEngine(h)
        }

        fun systemInfo(): String = WhisperNative.nativeSystemInfo()
    }
}
