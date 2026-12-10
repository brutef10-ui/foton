package com.foton.assistant.audio

/**
 * Определение основного тона по алгоритму YIN (de Cheveigné, Kawahara, 2002).
 * Буферы выделяются один раз, в рабочем цикле аллокаций нет.
 */
class Yin(
    private val sampleRate: Int,
    private val windowSize: Int = 1024,
    minHz: Float = 70f,
    maxHz: Float = 400f,
    private val threshold: Float = 0.15f,
) {
    private val minTau = (sampleRate / maxHz).toInt().coerceAtLeast(2)
    private val maxTau = (sampleRate / minHz).toInt().coerceAtMost(windowSize / 2)
    private val diff = FloatArray(maxTau + 1)

    /** @return частота в Гц или 0, если тон не найден (шум, шёпот, тишина). */
    fun detect(buf: FloatArray, offset: Int = 0): Float {
        val w = windowSize - maxTau
        // Разностная функция.
        for (tau in 1..maxTau) {
            var sum = 0f
            for (i in 0 until w) {
                val d = buf[offset + i] - buf[offset + i + tau]
                sum += d * d
            }
            diff[tau] = sum
        }
        // Накопленная нормированная разность.
        diff[0] = 1f
        var running = 0f
        for (tau in 1..maxTau) {
            running += diff[tau]
            diff[tau] = if (running > 0f) diff[tau] * tau / running else 1f
        }
        // Первый провал ниже порога.
        var tau = minTau
        while (tau <= maxTau) {
            if (diff[tau] < threshold) {
                while (tau + 1 <= maxTau && diff[tau + 1] < diff[tau]) tau++
                return sampleRate / interpolate(tau)
            }
            tau++
        }
        return 0f
    }

    private fun interpolate(tau: Int): Float {
        if (tau <= 1 || tau >= maxTau) return tau.toFloat()
        val s0 = diff[tau - 1]
        val s1 = diff[tau]
        val s2 = diff[tau + 1]
        val denom = 2f * (2f * s1 - s2 - s0)
        return if (denom == 0f) tau.toFloat() else tau + (s2 - s0) / denom
    }
}
