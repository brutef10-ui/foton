package com.foton.assistant.ui

import android.app.Activity
import android.os.Bundle
import com.foton.assistant.FotonApp

/**
 * Невидимая активность-переключатель: ярлык «Фотон вкл/выкл», двойное нажатие боковой кнопки,
 * «цифровой помощник» (ACTION_ASSIST / VOICE_COMMAND) и, возможно, клавиша Galaxy AI.
 * Пока она на экране, система разрешает запустить микрофон.
 */
class ToggleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FotonApp.get(this).controller.toggle("ярлык/ассистент")
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
