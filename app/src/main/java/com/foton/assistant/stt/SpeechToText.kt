package com.foton.assistant.stt

import android.os.SystemClock
import android.util.Log
import com.foton.whisper.WhisperEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

data class SttResult(val text: String?, val millis: Long)

/**
 * Whisper в собственном потоке: загрузка при активации, выгрузка при сне.
 * Все обращения к контексту идут через один поток, поэтому гонок нет.
 */
class SpeechToText {
    private val dispatcher: CoroutineDispatcher =
        Executors.newSingleThreadExecutor { r -> Thread(r, "foton-whisper") }.asCoroutineDispatcher()

    @Volatile private var engine: WhisperEngine? = null
    @Volatile private var loadedPath: String? = null

    val isLoaded: Boolean get() = engine != null

    /** Загружает модель (если ещё не загружена). Ошибка — исключение. */
    suspend fun load(modelFile: File) = withContext(dispatcher) {
        if (engine != null && loadedPath == modelFile.absolutePath) return@withContext
        engine?.close()
        engine = null
        require(modelFile.exists()) { "Нет файла модели ${modelFile.name}" }
        val t0 = SystemClock.elapsedRealtime()
        engine = WhisperEngine.load(modelFile.absolutePath, flashAttn = true)
        loadedPath = modelFile.absolutePath
        Log.i(TAG, "whisper loaded in ${SystemClock.elapsedRealtime() - t0} ms; ${WhisperEngine.systemInfo()}")
    }

    suspend fun transcribe(samples: FloatArray, threads: Int, fastMode: Boolean): SttResult = withContext(dispatcher) {
        val e = engine ?: error("Модель распознавания не загружена")
        val t0 = SystemClock.elapsedRealtime()
        val audioCtx = if (fastMode) fastAudioCtx(samples.size) else 0
        val tr = e.transcribe(samples, language = "ru", threads = threads, audioCtx = audioCtx)
        val text = tr?.let { TranscriptFilter.clean(it.text, it.noSpeechProb) }
        SttResult(text, SystemClock.elapsedRealtime() - t0)
    }

    /** Прервать текущее распознавание (если идёт). */
    fun abort() {
        engine?.abort()
    }

    suspend fun unload() = withContext(dispatcher) {
        engine?.close()
        engine = null
        loadedPath = null
    }

    /** Whisper кодирует 30 с окном; для короткой фразы хватает части контекста (50 кадров/с). */
    private fun fastAudioCtx(samples: Int): Int {
        val seconds = samples / WhisperEngine.SAMPLE_RATE.toFloat()
        val ctx = (seconds * 50f).toInt() + 128
        return (((ctx + 31) / 32) * 32).coerceIn(384, 1500)
    }

    companion object {
        private const val TAG = "FotonStt"
    }
}

/** Ожидание загрузки, общее для всех фраз одной сессии. */
typealias LoadGate = CompletableDeferred<Result<Unit>>
