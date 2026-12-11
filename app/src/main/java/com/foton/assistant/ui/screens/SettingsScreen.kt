package com.foton.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foton.assistant.FotonApp
import com.foton.assistant.core.DraftModelChoice
import com.foton.assistant.core.Hotkey
import com.foton.assistant.core.LlmModelChoice
import com.foton.assistant.core.OverlayCorner
import com.foton.assistant.service.FotonAccessibilityService
import com.foton.assistant.ui.Screen
import com.foton.assistant.ui.SectionCard
import com.foton.assistant.ui.theme.FotonMuted
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: FotonApp, onNavigate: (Screen) -> Unit) {
    val s by app.settings.state.collectAsState()
    val serviceOn by FotonAccessibilityService.connected.collectAsState()
    var recording by remember { mutableStateOf(false) }
    var hotkeyMessage by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { FotonAccessibilityService.instance?.cancelRecording() }
    }

    fun update(block: (com.foton.assistant.core.FotonSettings) -> com.foton.assistant.core.FotonSettings) {
        app.settings.update(block)
        app.controller.overlay.applySettings()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Настройки", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onNavigate(Screen.HOME) }) { Text("Назад") }
            }

            SectionCard("Сочетание клавиш") {
                Text("Сейчас: ${Hotkey.label(s.hotkey)}", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Срабатывает, когда клавиши зажаты вместе и отпущены за секунду без других клавиш. " +
                        "Нажатия не блокируются и не сохраняются.",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                if (recording) Text("Нажми новое сочетание и отпусти…", color = MaterialTheme.colorScheme.primary)
                hotkeyMessage?.let { Text(it, color = FotonMuted) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = serviceOn && !recording,
                        onClick = {
                            hotkeyMessage = null
                            recording = true
                            FotonAccessibilityService.instance?.recordHotkey { keys ->
                                recording = false
                                val err = Hotkey.validate(keys)
                                if (err != null) {
                                    hotkeyMessage = err
                                } else {
                                    app.settings.update { it.copy(hotkey = keys) }
                                    hotkeyMessage = "Сохранено: ${Hotkey.label(keys)}"
                                }
                            }
                        },
                    ) { Text("Записать новое") }
                    OutlinedButton(onClick = {
                        app.settings.update { it.copy(hotkey = Hotkey.DEFAULT) }
                        hotkeyMessage = "Сброшено на Ctrl + Shift"
                    }) { Text("Ctrl + Shift") }
                    OutlinedButton(onClick = { onNavigate(Screen.KEY_TEST) }) { Text("Тест клавиш") }
                }
                if (!serviceOn) Text("Запись работает, когда включена служба Фотона.", color = MaterialTheme.colorScheme.error)
            }

            SectionCard("Автоотключение без активности") {
                val options = listOf(0 to "Выкл", 1 to "1 мин", 5 to "5 мин", 10 to "10 мин")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    options.forEachIndexed { i, (minutes, label) ->
                        SegmentedButton(
                            selected = s.autoSleepMinutes == minutes,
                            onClick = { update { it.copy(autoSleepMinutes = minutes) } },
                            shape = SegmentedButtonDefaults.itemShape(i, options.size),
                        ) { Text(label) }
                    }
                }
            }

            SectionCard("Индикатор") {
                Text("Размер: ${s.overlaySizeDp} dp")
                Slider(
                    value = s.overlaySizeDp.toFloat(),
                    onValueChange = { v -> update { it.copy(overlaySizeDp = ((v / 8).roundToInt() * 8).coerceIn(48, 128)) } },
                    valueRange = 48f..128f,
                    steps = 9,
                )
                Text("Угол экрана")
                OverlayCorner.entries.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().selectable(
                            selected = s.overlayCorner == c && s.overlayX < 0,
                            onClick = { update { it.copy(overlayCorner = c, overlayX = -1, overlayY = -1) } },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = s.overlayCorner == c && s.overlayX < 0, onClick = null)
                        Text(c.title, Modifier.padding(start = 8.dp))
                    }
                }
                if (s.overlayX >= 0) Text("Круг перетащен вручную. Выбери угол, чтобы вернуть его.", color = FotonMuted)
            }

            SectionCard("Языковая модель") {
                LlmModelChoice.entries.forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = s.llmModel == m, onClick = { update { it.copy(llmModel = m) } }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = s.llmModel == m, onClick = null)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(m.title)
                            if (!app.models.isReady(m)) Text("не скачана — Мастер настройки → шаг 4", style = MaterialTheme.typography.bodySmall, color = FotonMuted)
                        }
                    }
                }
                Text("Потоков на генерацию: ${s.llmThreads}")
                Slider(
                    value = s.llmThreads.toFloat(),
                    onValueChange = { v -> update { it.copy(llmThreads = v.roundToInt().coerceIn(2, 8)) } },
                    valueRange = 2f..8f,
                    steps = 5,
                )
                Text("Потоков на чтение команды: ${s.llmBatchThreads}")
                Slider(
                    value = s.llmBatchThreads.toFloat(),
                    onValueChange = { v -> update { it.copy(llmBatchThreads = v.roundToInt().coerceIn(2, 8)) } },
                    valueRange = 2f..8f,
                    steps = 5,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Ускоритель")
                        Text(
                            if (app.models.isReady(DraftModelChoice.QWEN3_06B)) "Модель-черновик скачана. Ответы те же, быстрее."
                            else "Нужна модель-черновик: Мастер настройки → шаг 5.",
                            style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                        )
                    }
                    Switch(checked = s.speculative, onCheckedChange = { v -> update { it.copy(speculative = v) } })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Размышлять над задачами")
                        Text(
                            "Математика, логика, код, анализ: сначала рассуждает (до ~1000 токенов), потом отвечает. Точнее, но дольше.",
                            style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                        )
                    }
                    Switch(checked = s.thinkTasks, onCheckedChange = { v -> update { it.copy(thinkTasks = v) } })
                }
                Text("Держать модель в памяти после сна")
                val keep = listOf(0 to "Сразу выгружать", 5 to "5 мин", 15 to "15 мин", 60 to "1 час", -1 to "Всегда")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    keep.forEachIndexed { i, (minutes, label) ->
                        SegmentedButton(
                            selected = s.keepModelMinutes == minutes,
                            onClick = { update { it.copy(keepModelMinutes = minutes) } },
                            shape = SegmentedButtonDefaults.itemShape(i, keep.size),
                        ) { Text(label, maxLines = 1) }
                    }
                }
                Text(
                    "Пока модель в памяти, повторное включение — мгновенное. Батарею это не тратит, только оперативную память; " +
                        "если её не хватит, система сама закроет Фотона, и в следующий раз он загрузится заново.",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                Text(
                    "Подбирай по скорости в ленте (ток/с). Смена модели, ускорителя или потоков применяется при следующем включении.",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onNavigate(Screen.TEXT_TEST) }) { Text("Проверка текстом") }
                    OutlinedButton(onClick = { app.controller.clearLlmCache() }) { Text("Сбросить кэш промпта") }
                }
            }
        }
    }
}
