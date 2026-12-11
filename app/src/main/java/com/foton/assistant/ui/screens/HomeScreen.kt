package com.foton.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foton.assistant.BuildConfigInfo
import com.foton.assistant.FotonApp
import com.foton.assistant.assistant.AssistantController
import com.foton.assistant.core.Hotkey
import com.foton.assistant.service.FotonAccessibilityService
import com.foton.assistant.ui.PixelOrbPreview
import com.foton.assistant.ui.Screen
import com.foton.assistant.ui.SectionCard
import com.foton.assistant.ui.StatusLine
import com.foton.assistant.ui.rememberModelReady
import com.foton.assistant.ui.rememberResumeTick
import com.foton.assistant.ui.theme.FotonMuted
import com.foton.assistant.util.SystemAccess
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(app: FotonApp, onNavigate: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val tick = rememberResumeTick()
    val mode by app.controller.mode.collectAsState()
    val status by app.controller.status.collectAsState()
    val history by app.controller.history.items.collectAsState()
    val settings by app.settings.state.collectAsState()
    val serviceOn by FotonAccessibilityService.connected.collectAsState()
    var demoTyping by remember { mutableStateOf(false) }
    var demoThinking by remember { mutableStateOf(false) }

    val llmOk = rememberModelReady(app.models, settings.llmModel)
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(top = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PixelOrbPreview(size = 160.dp, typing = demoTyping, thinking = demoThinking)
                Text("Фотон", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(
                    "${if (mode == AssistantController.Mode.ACTIVE) "● " else ""}$status · версия ${BuildConfigInfo.versionName(ctx)}",
                    color = FotonMuted,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = demoTyping, onClick = { demoTyping = !demoTyping }, label = { Text("Демо: печатаю") })
                    FilterChip(selected = demoThinking, onClick = { demoThinking = !demoThinking }, label = { Text("Демо: думает") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { app.controller.toggle("кнопка в приложении") }) {
                        Text(if (mode == AssistantController.Mode.ACTIVE) "Выключить" else "Включить")
                    }
                    OutlinedButton(onClick = { onNavigate(Screen.SETTINGS) }) { Text("Настройки") }
                    OutlinedButton(onClick = { onNavigate(Screen.SETUP) }) { Text("Мастер настройки") }
                    OutlinedButton(onClick = { onNavigate(Screen.TEXT_TEST) }) { Text("Проверка текстом") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { onNavigate(Screen.MEMORY) }) { Text("Правила и память") }
                    OutlinedButton(onClick = { onNavigate(Screen.PERMISSIONS) }) { Text("Разрешения") }
                    OutlinedButton(onClick = { onNavigate(Screen.RESEARCH) }) { Text("Исследования") }
                }
            }
        }
        item {
            Column(Modifier.widthIn(max = 720.dp)) {
                SectionCard("Готовность") {
                    StatusLine(serviceOn, if (serviceOn) "Служба Фотона работает: ${Hotkey.label(settings.hotkey)} включает и выключает" else "Служба спец. возможностей выключена")
                    StatusLine(llmOk, if (llmOk) "Языковая модель готова" else "Языковая модель Qwen не скачана")
                    if (!serviceOn || !llmOk) {
                        TextButton(onClick = { onNavigate(Screen.SETUP) }) { Text("Открыть мастер настройки") }
                    }
                }
            }
        }
        item {
            Row(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Лента", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                if (history.isNotEmpty()) TextButton(onClick = { app.controller.history.clear() }) { Text("Очистить") }
            }
        }
        if (history.isEmpty()) {
            item { Text("Здесь появятся команды и что Фотон сделал.", color = FotonMuted) }
        }
        items(history, key = { it.time }) { e ->
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
                SectionCard(timeFmt.format(Date(e.time))) {
                    Text(e.heard, style = MaterialTheme.typography.bodyLarge)
                    Text(e.reply, color = if (e.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    if (e.details.isNotEmpty()) Text(e.details, color = FotonMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { Spacer(Modifier.padding(12.dp)) }
    }
}
