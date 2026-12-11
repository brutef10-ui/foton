package com.foton.assistant.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.foton.assistant.FotonApp
import com.foton.assistant.ui.screens.HomeScreen
import com.foton.assistant.ui.screens.KeyTestScreen
import com.foton.assistant.ui.screens.MemoryScreen
import com.foton.assistant.ui.screens.PermissionsScreen
import com.foton.assistant.ui.screens.ResearchScreen
import com.foton.assistant.ui.screens.SettingsScreen
import com.foton.assistant.ui.screens.SetupScreen
import com.foton.assistant.ui.screens.TextTestScreen
import com.foton.assistant.ui.theme.FotonTheme

enum class Screen { HOME, SETUP, SETTINGS, KEY_TEST, TEXT_TEST, PERMISSIONS, MEMORY, RESEARCH }

class MainActivity : ComponentActivity() {
    /** Экран, который просят открыть из уведомления. */
    private val requestedScreen = mutableStateOf<Screen?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent?.getStringExtra(EXTRA_SCREEN)?.let { name -> runCatching { Screen.valueOf(name) }.getOrNull()?.let { requestedScreen.value = it } }
    }

    companion object {
        const val EXTRA_SCREEN = "foton_screen"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        enableEdgeToEdge()
        val app = FotonApp.get(this)
        setContent {
            FotonTheme {
                var screen by rememberSaveable {
                    mutableStateOf(if (app.settings.current.setupDone) Screen.HOME else Screen.SETUP)
                }
                val requested by requestedScreen
                LaunchedEffect(requested) {
                    requested?.let { screen = it; requestedScreen.value = null }
                }
                BackHandler(enabled = screen != Screen.HOME) {
                    screen = if (screen == Screen.KEY_TEST) Screen.SETTINGS else Screen.HOME
                }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.safeDrawingPadding()) {
                        when (screen) {
                            Screen.HOME -> HomeScreen(app, onNavigate = { screen = it })
                            Screen.SETUP -> SetupScreen(app, onDone = {
                                app.settings.update { it.copy(setupDone = true) }
                                screen = Screen.HOME
                            })
                            Screen.SETTINGS -> SettingsScreen(app, onNavigate = { screen = it })
                            Screen.KEY_TEST -> KeyTestScreen(onBack = { screen = Screen.SETTINGS })
                            Screen.TEXT_TEST -> TextTestScreen(app, onBack = { screen = Screen.HOME })
                            Screen.PERMISSIONS -> PermissionsScreen(app, onBack = { screen = Screen.HOME })
                            Screen.MEMORY -> MemoryScreen(app, onBack = { screen = Screen.HOME })
                            Screen.RESEARCH -> ResearchScreen(app, onBack = { screen = Screen.HOME })
                        }
                    }
                }
            }
        }
    }
}
