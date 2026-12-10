package com.foton.assistant.audio

/**
 * Нарезает поток на фразы для Whisper: старт по началу речи (с захватом ~400 мс до него),
 * конец — после паузы [endSilenceMs]. Слишком короткие всплески (щелчки, кашель) отбрасываются.
 */
class UtteranceSegmenter(
    private val sampleRate: Int = 16_000,
    var endSilenceMs: Int = 800,
    private val preRollMs: Int = 400,
    private val maxUtteranceMs: Int = 25_000,
    private val minVoicedMs: Int = 250,
    private val onUtterance: (FloatArray) -> Unit,
) {
    private val preRoll = FloatArray(sampleRate * preRollMs / 1000)
    private var preRollFill = 0
    private var preRollPos = 0

    private var buffer = FloatArray(sampleRate * 4)
    private var length = 0
    private var active = false
    private var silenceMs = 0
    private var voicedMs = 0

    fun reset() {
        active = false
        length = 0
        silenceMs = 0
        voicedMs = 0
        preRollFill = 0
        preRollPos = 0
    }

    fun push(frame: FloatArray, voiced: Boolean) {
        val frameMs = frame.size * 1000 / sampleRate
        if (!active) {
            if (voiced) {
                active = true
                length = 0
                silenceMs = 0
                voicedMs = frameMs
                appendPreRoll()
                append(frame)
            } else {
                pushPreRoll(frame)
            }
            return
        }
        append(frame)
        if (voiced) {
            voicedMs += frameMs
            silenceMs = 0
        } else {
            silenceMs += frameMs
        }
        val durationMs = length * 1000 / sampleRate
        if (silenceMs >= endSilenceMs || durationMs >= maxUtteranceMs) finish()
    }

    private fun finish() {
        active = false
        val enough = voicedMs >= minVoicedMs
        // Хвост тишины длиннее 300 мс Whisper не нужен.
        val tailTrim = ((silenceMs - 300).coerceAtLeast(0)) * sampleRate / 1000
        val n = (length - tailTrim).coerceAtLeast(0)
        val out = if (enough && n > 0) buffer.copyOf(n) else null
        length = 0
        silenceMs = 0
        voicedMs = 0
        preRollFill = 0
        preRollPos = 0
        if (out != null) onUtterance(out)
    }

    private fun append(frame: FloatArray) {
        ensure(length + frame.size)
        System.arraycopy(frame, 0, buffer, length, frame.size)
        length += frame.size
    }

    private fun ensure(size: Int) {
        if (size > buffer.size) buffer = buffer.copyOf(maxOf(size, buffer.size * 2))
    }

    private fun pushPreRoll(frame: FloatArray) {
        for (s in frame) {
            preRoll[preRollPos] = s
            preRollPos = (preRollPos + 1) % preRoll.size
        }
        preRollFill = (preRollFill + frame.size).coerceAtMost(preRoll.size)
    }

    private fun appendPreRoll() {
        if (preRollFill == 0) return
        ensure(length + preRollFill)
        val start = (preRollPos - preRollFill + preRoll.size) % preRoll.size
        for (i in 0 until preRollFill) buffer[length + i] = preRoll[(start + i) % preRoll.size]
        length += preRollFill
        preRollFill = 0
        preRollPos = 0
    }
}
