package com.foton.assistant.audio

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** Снимок состояния голоса для индикатора. */
data class VoiceLevel(
    /** Громкость 0..1, сглаженная. */
    val level: Float,
    /** Основной тон в Гц, сглаженный; 0 — неизвестен. */
    val pitchHz: Float,
    /** «Говорит» с задержкой отпускания ~300 мс, чтобы цвет не мигал. */
    val speaking: Boolean,
)

/**
 * Анализ потока 16 кГц кадрами по 20 мс: громкость (RMS), тон (YIN), «говорит/молчит».
 * Порог речи адаптивный: следит за уровнем фонового шума.
 */
class VoiceAnalyzer(private val sampleRate: Int = 16_000) {
    val frameSize = sampleRate / 50 // 20 мс

    /** 0 — низкая чувствительность (шумно вокруг), 2 — высокая (тихий голос). */
    var sensitivity: Int = 1

    private val yin = Yin(sampleRate, windowSize = 1024)
    private val history = FloatArray(1024)
    private var historyFill = 0
    private var frameCounter = 0

    private var noiseFloorDb = -60f
    private var smoothedLevel = 0f
    private var smoothedPitch = 0f
    private val recentPitch = FloatArray(3)
    private var pitchIdx = 0

    private var aboveFrames = 0
    private var belowMs = 0
    var speaking = false
        private set

    /** Мгновенное решение «в кадре есть речь» (без задержки для цвета) — для нарезки фраз. */
    var voicedNow = false
        private set

    var lastDb = -90f
        private set

    fun reset() {
        historyFill = 0
        smoothedLevel = 0f
        smoothedPitch = 0f
        aboveFrames = 0
        belowMs = 0
        speaking = false
        voicedNow = false
    }

    fun process(frame: FloatArray): VoiceLevel {
        // Громкость.
        var sum = 0.0
        for (s in frame) sum += (s * s).toDouble()
        val rms = sqrt(sum / frame.size).toFloat()
        val db = 20f * log10(rms + 1e-9f)
        lastDb = db

        // Фоновый шум: быстро вниз, медленно вверх (~1 дБ/с).
        if (db < noiseFloorDb) noiseFloorDb += (db - noiseFloorDb) * 0.2f
        else if (!speaking) noiseFloorDb += 0.02f
        noiseFloorDb = noiseFloorDb.coerceIn(-80f, -30f)

        val margin = when (sensitivity) { 0 -> 16f; 2 -> 8f; else -> 12f }
        val absMin = when (sensitivity) { 0 -> -42f; 2 -> -55f; else -> -50f }
        val thrOn = max(noiseFloorDb + margin, absMin)
        val thrOff = thrOn - 4f

        voicedNow = db > thrOn || (speaking && db > thrOff)
        if (db > thrOn) {
            aboveFrames++
            belowMs = 0
            if (aboveFrames >= 2) speaking = true
        } else {
            aboveFrames = 0
            if (db < thrOff) {
                belowMs += 20
                if (belowMs >= HANG_MS) speaking = false
            }
        }

        // Громкость 0..1 для амплитуды волны.
        val norm = ((db - (noiseFloorDb + 4f)) / (-12f - (noiseFloorDb + 4f))).coerceIn(0f, 1f)
        val k = if (norm > smoothedLevel) 0.5f else 0.15f
        smoothedLevel += (norm - smoothedLevel) * k

        // История для YIN.
        pushHistory(frame)
        frameCounter++
        if (speaking && historyFill >= history.size && frameCounter % 2 == 0) {
            val hz = yin.detect(history)
            if (hz > 0f) {
                recentPitch[pitchIdx++ % recentPitch.size] = hz
                val med = median3(recentPitch)
                smoothedPitch = if (smoothedPitch == 0f) med else smoothedPitch + (med - smoothedPitch) * 0.3f
            }
        } else if (!speaking) {
            smoothedPitch *= 0.98f
            if (smoothedPitch < 50f) smoothedPitch = 0f
        }
        return VoiceLevel(smoothedLevel, smoothedPitch, speaking)
    }

    private fun pushHistory(frame: FloatArray) {
        val n = frame.size
        if (n >= history.size) {
            System.arraycopy(frame, n - history.size, history, 0, history.size)
            historyFill = history.size
            return
        }
        System.arraycopy(history, n, history, 0, history.size - n)
        System.arraycopy(frame, 0, history, history.size - n, n)
        historyFill = (historyFill + n).coerceAtMost(history.size)
    }

    private fun median3(a: FloatArray): Float {
        val x = a[0]; val y = a[1]; val z = a[2]
        return max(minOf(x, y), minOf(max(x, y), z))
    }

    companion object {
        const val HANG_MS = 300
    }
}
