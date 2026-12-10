package com.foton.assistant.hotkey

import com.foton.assistant.core.Hotkey

/**
 * Распознаёт «аккорд»: все клавиши сочетания зажаты вместе и отпущены,
 * между нажатием и отпусканием не было других клавиш, всё уложилось в [windowMs].
 * Так Ctrl+Shift срабатывает, а Ctrl+Shift+Z / Ctrl+Shift+T — нет.
 *
 * События ничего не блокируют и нигде не сохраняются: детектор держит только
 * множество зажатых сейчас клавиш.
 *
 * В режиме записи ([startRecording]) первый законченный аккорд отдаётся в колбэк
 * как новое сочетание.
 */
class HotkeyDetector(
    combo: List<Int>,
    private val windowMs: Long = 1000,
    private val onTrigger: () -> Unit,
) {
    @Volatile
    private var combo: Set<Int> = combo.map(Hotkey::normalize).toSet()

    private val down = HashSet<Int>()
    private val pressedInChord = LinkedHashSet<Int>()
    private var chordStart = 0L
    private var lastEvent = 0L
    private var valid = false
    private var comboReached = false

    private var recorder: ((List<Int>) -> Unit)? = null

    fun setCombo(keys: List<Int>) {
        combo = keys.map(Hotkey::normalize).toSet()
        reset()
    }

    fun startRecording(onRecorded: (List<Int>) -> Unit) {
        recorder = onRecorded
        reset()
    }

    fun cancelRecording() {
        recorder = null
    }

    val isRecording: Boolean get() = recorder != null

    /** @return true, если сработало сочетание (для тестов). */
    fun onKey(keyCode: Int, isDown: Boolean, repeatCount: Int, timeMs: Long): Boolean {
        val code = Hotkey.normalize(keyCode)
        // Потерянное «отпускание» (смена окна, сон) не должно заклинить детектор.
        if (down.isNotEmpty() && timeMs - lastEvent > STALE_MS) reset()
        lastEvent = timeMs

        if (isDown) {
            if (repeatCount > 0) return false // автоповтор при удержании
            if (down.isEmpty()) {
                chordStart = timeMs
                valid = true
                comboReached = false
                pressedInChord.clear()
            }
            down += code
            pressedInChord += code
            if (recorder == null) {
                if (code !in combo) valid = false
                if (valid && down.containsAll(combo)) comboReached = true
            }
            return false
        }

        if (!down.remove(code)) return false
        if (down.isNotEmpty()) return false

        // Все клавиши отпущены — аккорд закончен.
        val duration = timeMs - chordStart
        val rec = recorder
        if (rec != null) {
            if (duration <= RECORD_WINDOW_MS && pressedInChord.isNotEmpty()) {
                recorder = null
                rec(Hotkey.sorted(pressedInChord))
            }
            pressedInChord.clear()
            return false
        }
        val fired = valid && comboReached && duration <= windowMs
        valid = false
        comboReached = false
        pressedInChord.clear()
        if (fired) onTrigger()
        return fired
    }

    fun reset() {
        down.clear()
        pressedInChord.clear()
        valid = false
        comboReached = false
    }

    companion object {
        private const val STALE_MS = 4000L
        private const val RECORD_WINDOW_MS = 3000L
    }
}
