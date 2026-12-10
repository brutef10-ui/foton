package com.foton.assistant.core

import android.view.KeyEvent

/** Сочетание клавиш: нормализованные коды (левый и правый Ctrl — одна клавиша и т.п.). */
object Hotkey {
    val DEFAULT: List<Int> = listOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_SHIFT_LEFT)

    private val MODIFIERS = setOf(
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_SHIFT_LEFT,
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_META_LEFT,
    )

    fun normalize(keyCode: Int): Int = when (keyCode) {
        KeyEvent.KEYCODE_CTRL_RIGHT -> KeyEvent.KEYCODE_CTRL_LEFT
        KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.KEYCODE_SHIFT_LEFT
        KeyEvent.KEYCODE_ALT_RIGHT -> KeyEvent.KEYCODE_ALT_LEFT
        KeyEvent.KEYCODE_META_RIGHT -> KeyEvent.KEYCODE_META_LEFT
        else -> keyCode
    }

    fun isModifier(keyCode: Int): Boolean = normalize(keyCode) in MODIFIERS

    /** Порядок: сначала модификаторы, потом остальное. */
    fun sorted(keys: Collection<Int>): List<Int> =
        keys.map(::normalize).distinct().sortedWith(compareBy({ if (it in MODIFIERS) 0 else 1 }, { it }))

    fun serialize(keys: List<Int>): String = keys.joinToString(",")

    fun parse(s: String?): List<Int>? =
        s?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.isNotEmpty() }

    fun label(keyCode: Int): String = when (normalize(keyCode)) {
        KeyEvent.KEYCODE_CTRL_LEFT -> "Ctrl"
        KeyEvent.KEYCODE_SHIFT_LEFT -> "Shift"
        KeyEvent.KEYCODE_ALT_LEFT -> "Alt"
        KeyEvent.KEYCODE_META_LEFT -> "Win/Meta"
        KeyEvent.KEYCODE_SPACE -> "Пробел"
        else -> KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
    }

    fun label(keys: List<Int>): String = keys.joinToString(" + ") { label(it) }

    /**
     * Одиночная печатная клавиша как сочетание сломает набор текста.
     * Возвращает текст ошибки или null, если сочетание годится.
     */
    fun validate(keys: List<Int>): String? {
        if (keys.isEmpty()) return "Пустое сочетание"
        if (keys.size == 1) {
            val k = keys[0]
            val printing = (k in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) ||
                (k in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) ||
                k == KeyEvent.KEYCODE_SPACE || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_DEL ||
                k == KeyEvent.KEYCODE_TAB
            if (printing) return "Одна клавиша-символ сломает набор текста — добавь модификатор"
        }
        return null
    }
}
