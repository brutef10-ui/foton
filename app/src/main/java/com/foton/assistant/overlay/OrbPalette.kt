package com.foton.assistant.overlay

/**
 * Ограниченная палитра индикатора: контур + 4 оттенка на цвет.
 * Переход синий → зелёный идёт ступенями через промежуточные палитры (без градиента).
 */
object OrbPalette {
    const val OUTLINE = 0
    const val BG = 1
    const val BACK = 2
    const val FRONT = 3
    const val CREST = 4

    private val BLUE = intArrayOf(0xFF0A1030.toInt(), 0xFF13245E.toInt(), 0xFF2350B8.toInt(), 0xFF3D86F0.toInt(), 0xFFA8D8FF.toInt())
    private val GREEN = intArrayOf(0xFF06200F.toInt(), 0xFF0E4A25.toInt(), 0xFF1C8A3E.toInt(), 0xFF35C761.toInt(), 0xFFB4F7A8.toInt())

    /** Число ступеней между синим и зелёным включительно. */
    const val STEPS = 5

    /** RAMP[i][shade]: i = 0 — синий, STEPS-1 — зелёный. */
    val RAMP: Array<IntArray> = Array(STEPS) { i ->
        val t = i / (STEPS - 1f)
        IntArray(BLUE.size) { s -> mix(BLUE[s], GREEN[s], t) }
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(c: Int, sh: Int) = (c shr sh) and 0xFF
        fun lerp(x: Int, y: Int) = (x + (y - x) * t + 0.5f).toInt().coerceIn(0, 255)
        val r = lerp(ch(a, 16), ch(b, 16))
        val g = lerp(ch(a, 8), ch(b, 8))
        val bl = lerp(ch(a, 0), ch(b, 0))
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }
}
