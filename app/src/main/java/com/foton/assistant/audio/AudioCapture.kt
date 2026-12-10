package com.foton.assistant.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log

/**
 * Захват микрофона 16 кГц моно в отдельном потоке. Аудио нигде не сохраняется:
 * кадры живут только в памяти и уходят в анализатор и нарезчик фраз.
 */
class AudioCapture(
    private val sampleRate: Int = 16_000,
    private val onFrame: (FloatArray) -> Unit,
    /** Система отдаёт тишину из нулей: микрофон заглушён (фоновое ограничение, приватность). */
    private val onSilenced: () -> Unit,
    private val onError: (String) -> Unit,
) {
    @Volatile private var running = false
    private var thread: Thread? = null

    val isRunning: Boolean get() = running

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "foton-mic").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val frameSize = sampleRate / 50
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, frameSize * 2 * 8),
            )
        } catch (e: Exception) {
            running = false
            onError("Микрофон недоступен: ${e.message}")
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            running = false
            onError("Микрофон не инициализировался (нет разрешения или занят)")
            return
        }
        val pcm = ShortArray(frameSize)
        var zeroMs = 0
        var silencedReported = false
        try {
            record.startRecording()
            while (running) {
                var read = 0
                while (read < frameSize && running) {
                    val n = record.read(pcm, read, frameSize - read)
                    if (n < 0) throw IllegalStateException("AudioRecord.read = $n")
                    read += n
                }
                if (!running) break
                val frame = FloatArray(frameSize)
                var allZero = true
                for (i in 0 until frameSize) {
                    val s = pcm[i]
                    if (s.toInt() != 0) allZero = false
                    frame[i] = s / 32768f
                }
                if (allZero) {
                    zeroMs += 20
                    if (zeroMs >= 3000 && !silencedReported) {
                        silencedReported = true
                        onSilenced()
                    }
                } else {
                    zeroMs = 0
                }
                onFrame(frame)
            }
        } catch (e: Exception) {
            Log.w(TAG, "mic loop failed", e)
            onError("Ошибка микрофона: ${e.message}")
        } finally {
            runCatching { record.stop() }
            record.release()
            running = false
        }
    }

    companion object {
        private const val TAG = "FotonMic"
    }
}
