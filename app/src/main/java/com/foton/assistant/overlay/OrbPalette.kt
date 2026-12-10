package com.foton.assistant.overlay

/**
 * Ограниченная палитра круга: 7 оттенков на цвет (0 — контур, 6 — блик).
 * Синий — ждёт ввода, зелёный — печатаешь, фиолетовый — думает, красный — ошибка.
 */
object OrbPalette {
    const val SHADES = 7

    val BLUE = intArrayOf(0xFF050A1C, 0xFF0B1A47, 0xFF12307E, 0xFF1C4FBF, 0xFF2F7BEF, 0xFF6FB4FF, 0xFFD2EEFF)
    val GREEN = intArrayOf(0xFF03140B, 0xFF07361C, 0xFF0D6131, 0xFF169449, 0xFF29C866, 0xFF7EEB9B, 0xFFDBFFE2)
    val VIOLET = intArrayOf(0xFF0C061C, 0xFF1F0F4A, 0xFF361C86, 0xFF5530C2, 0xFF8150EE, 0xFFB38CFF, 0xFFF0E4FF)
    val RED = intArrayOf(0xFF1A0507, 0xFF420C12, 0xFF7A1720, 0xFFB52A30, 0xFFE8504A, 0xFFFF9A8C, 0xFFFFE2DC)

    /** Число ступеней перехода синий → зелёный (переход ступенчатый, без плавного градиента). */
    const val STEPS = 4

    /** BLUE_GREEN[i]: i = 0 — синий, STEPS — зелёный. */
    val BLUE_GREEN: Array<IntArray> = Array(STEPS + 1) { i -> mix(BLUE, GREEN, i / STEPS.toFloat()) }

    fun mix(a: IntArray, b: IntArray, t: Float): IntArray = IntArray(a.size) { mix(a[it], b[it], t) }

    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(c: Int, sh: Int) = (c shr sh) and 0xFF
        fun lerp(x: Int, y: Int) = (x + (y - x) * t + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (lerp(ch(a, 16), ch(b, 16)) shl 16) or (lerp(ch(a, 8), ch(b, 8)) shl 8) or lerp(ch(a, 0), ch(b, 0))
    }

    private fun intArrayOf(vararg v: Long): IntArray = IntArray(v.size) { v[it].toInt() }
}
