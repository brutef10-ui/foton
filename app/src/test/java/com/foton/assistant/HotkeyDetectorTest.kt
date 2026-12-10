package com.foton.assistant

import com.foton.assistant.hotkey.HotkeyDetector
import org.junit.Assert.assertEquals
import org.junit.Test

class HotkeyDetectorTest {
    private val CTRL = 113 // KEYCODE_CTRL_LEFT
    private val CTRL_R = 114
    private val SHIFT = 59 // KEYCODE_SHIFT_LEFT
    private val SHIFT_R = 60
    private val Z = 54
    private val T = 48

    private fun detector(counter: IntArray) = HotkeyDetector(listOf(CTRL, SHIFT)) { counter[0]++ }

    @Test fun ctrlShiftTriggers() {
        val n = intArrayOf(0)
        val d = detector(n)
        d.onKey(CTRL, true, 0, 0); d.onKey(SHIFT, true, 0, 50)
        d.onKey(SHIFT, false, 0, 150); d.onKey(CTRL, false, 0, 200)
        assertEquals(1, n[0])
    }

    @Test fun rightModifiersCount() {
        val n = intArrayOf(0)
        val d = detector(n)
        d.onKey(SHIFT_R, true, 0, 0); d.onKey(CTRL_R, true, 0, 30)
        d.onKey(CTRL_R, false, 0, 100); d.onKey(SHIFT_R, false, 0, 120)
        assertEquals(1, n[0])
    }

    @Test fun ctrlShiftZDoesNotTrigger() {
        val n = intArrayOf(0)
        val d = detector(n)
        d.onKey(CTRL, true, 0, 0); d.onKey(SHIFT, true, 0, 50)
        d.onKey(Z, true, 0, 100); d.onKey(Z, false, 0, 150)
        d.onKey(SHIFT, false, 0, 200); d.onKey(CTRL, false, 0, 250)
        assertEquals(0, n[0])
    }

    @Test fun tooSlowDoesNotTrigger() {
        val n = intArrayOf(0)
        val d = detector(n)
        d.onKey(CTRL, true, 0, 0); d.onKey(SHIFT, true, 0, 50)
        d.onKey(SHIFT, true, 5, 600) // автоповтор
        d.onKey(SHIFT, false, 0, 1300); d.onKey(CTRL, false, 0, 1350)
        assertEquals(0, n[0])
    }

    @Test fun onlyCtrlDoesNotTrigger() {
        val n = intArrayOf(0)
        val d = detector(n)
        d.onKey(CTRL, true, 0, 0); d.onKey(CTRL, false, 0, 100)
        d.onKey(SHIFT, true, 0, 200); d.onKey(SHIFT, false, 0, 300)
        assertEquals(0, n[0])
    }

    @Test fun nextChordAfterInvalidStillWorks() {
        val n = intArrayOf(0)
        val d = detector(n)
        d.onKey(CTRL, true, 0, 0); d.onKey(SHIFT, true, 0, 10); d.onKey(T, true, 0, 20)
        d.onKey(T, false, 0, 30); d.onKey(SHIFT, false, 0, 40); d.onKey(CTRL, false, 0, 50)
        d.onKey(CTRL, true, 0, 500); d.onKey(SHIFT, true, 0, 510)
        d.onKey(CTRL, false, 0, 600); d.onKey(SHIFT, false, 0, 610)
        assertEquals(1, n[0])
    }

    @Test fun lostKeyUpDoesNotStick() {
        val n = intArrayOf(0)
        val d = detector(n)
        d.onKey(Z, true, 0, 0) // отпускание потерялось
        d.onKey(CTRL, true, 0, 10_000); d.onKey(SHIFT, true, 0, 10_050)
        d.onKey(SHIFT, false, 0, 10_100); d.onKey(CTRL, false, 0, 10_150)
        assertEquals(1, n[0])
    }

    @Test fun recordingCapturesNewCombo() {
        val n = intArrayOf(0)
        val d = detector(n)
        var recorded: List<Int>? = null
        d.startRecording { recorded = it }
        d.onKey(SHIFT, true, 0, 0); d.onKey(Z, true, 0, 20)
        d.onKey(Z, false, 0, 100); d.onKey(SHIFT, false, 0, 120)
        assertEquals(listOf(SHIFT, Z), recorded)
        assertEquals(0, n[0])
    }
}
