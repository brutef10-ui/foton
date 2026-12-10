package com.foton.assistant.service

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.foton.assistant.FotonApp
import com.foton.assistant.core.Hotkey
import com.foton.assistant.hotkey.HotkeyDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Служба спец. возможностей: перехват сочетания клавиш и окно-оверлей.
 * Клавиши никогда не блокируются (onKeyEvent всегда false) и не записываются.
 */
class FotonAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var detector: HotkeyDetector

    override fun onServiceConnected() {
        super.onServiceConnected()
        val app = FotonApp.get(this)
        detector = HotkeyDetector(app.settings.current.hotkey) {
            app.controller.toggle("сочетание клавиш")
        }
        scope.launch {
            app.settings.state.map { it.hotkey }.distinctUntilChanged().collect { detector.setCombo(it) }
        }
        instance = this
        _connected.value = true
        app.controller.overlay.attachAccessibility(this)
        app.controller.onAccessibilityConnected()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!::detector.isInitialized) return false
        if (keyTestEnabled) {
            _keyTest.value = KeyTestEvent(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.scanCode, System.nanoTime())
        }
        detector.onKey(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount, event.eventTime)
        return false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    private fun disconnect() {
        if (instance === this) {
            instance = null
            _connected.value = false
            FotonApp.get(this).controller.onAccessibilityLost()
        }
        scope.cancel()
    }

    /** Запись нового сочетания: следующий аккорд клавиш. */
    fun recordHotkey(onRecorded: (List<Int>) -> Unit) {
        if (::detector.isInitialized) detector.startRecording(onRecorded)
    }

    fun cancelRecording() {
        if (::detector.isInitialized) detector.cancelRecording()
    }

    data class KeyTestEvent(val keyCode: Int, val down: Boolean, val scanCode: Int, val stamp: Long) {
        val label: String get() = Hotkey.label(keyCode)
    }

    companion object {
        @Volatile var instance: FotonAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()

        /** Тест клавиш: события показываются только пока открыт экран теста, ничего не хранится. */
        @Volatile var keyTestEnabled = false
        private val _keyTest = MutableStateFlow<KeyTestEvent?>(null)
        val keyTest: StateFlow<KeyTestEvent?> = _keyTest.asStateFlow()

        fun clearKeyTest() {
            _keyTest.value = null
        }
    }
}
