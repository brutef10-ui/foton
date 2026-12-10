package com.foton.assistant.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foton.assistant.FotonApp
import com.foton.assistant.assistant.AssistantController
import com.foton.assistant.core.Hotkey
import com.foton.assistant.core.LlmModelChoice
import com.foton.assistant.core.WhisperModelChoice
import com.foton.assistant.service.FotonAccessibilityService
import com.foton.assistant.ui.ModelPicker
import com.foton.assistant.ui.SectionCard
import com.foton.assistant.ui.StatusLine
import com.foton.assistant.ui.rememberResumeTick
import com.foton.assistant.ui.theme.FotonMuted
import com.foton.assistant.util.SystemAccess

@Composable
fun SetupScreen(app: FotonApp, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var bump by remember { mutableIntStateOf(0) }
    val tick = rememberResumeTick() + bump
    val settings by app.settings.state.collectAsState()
    val serviceOn by FotonAccessibilityService.connected.collectAsState()
    val mode by app.controller.mode.collectAsState()

    val micOk = remember(tick) { SystemAccess.micGranted(ctx) }
    val notifOk = remember(tick) { SystemAccess.notificationsGranted(ctx) }
    val a11yEnabled = remember(tick) { SystemAccess.accessibilityEnabled(ctx) }
    val batteryOk = remember(tick) { SystemAccess.batteryUnrestricted(ctx) }
    val overlayOk = remember(tick) { SystemAccess.overlayAllowed(ctx) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { bump++ }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Настройка Фотона", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Пройди шаги по порядку. Всё работает на планшете, аудио никуда не отправляется.", color = FotonMuted)

            SectionCard("1. Микрофон") {
                StatusLine(micOk, if (micOk) "Разрешён" else "Нужен, чтобы слышать команды")
                if (!micOk) Button(onClick = { permLauncher.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Разрешить") }
            }

            SectionCard("2. Уведомления") {
                StatusLine(notifOk, if (notifOk) "Разрешены" else "Для значка «Фотон слушает» и итогов задач")
                if (!notifOk) Button(onClick = { permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Разрешить") }
            }

            SectionCard("3. Служба спец. возможностей") {
                StatusLine(serviceOn, when {
                    serviceOn -> "Работает: перехват ${Hotkey.label(settings.hotkey)} и круг поверх экрана"
                    a11yEnabled -> "Включена, но ещё не подключилась — выключи и включи её снова"
                    else -> "Выключена"
                })
                Text(
                    "Настройки → Спец. возможности → Установленные приложения → Фотон → Вкл.\n" +
                        "Если переключатель серый («Ограниченная настройка»): открой «О приложении», " +
                        "нажми ⋮ справа сверху → «Разрешить ограниченные настройки», затем вернись сюда.",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { SystemAccess.openAccessibilitySettings(ctx) }) { Text("Открыть") }
                    OutlinedButton(onClick = { SystemAccess.openAppDetails(ctx) }) { Text("О приложении") }
                }
            }

            SectionCard("4. Батарея") {
                StatusLine(batteryOk, if (batteryOk) "Оптимизация батареи отключена" else "Система может усыпить Фотона")
                Text(
                    "Samsung: Батарея → Ограничения фонового использования → «Приложения, которые никогда не спят» → добавь Фотон.",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!batteryOk) Button(onClick = { SystemAccess.requestIgnoreBattery(ctx) }) { Text("Без ограничений") }
                    OutlinedButton(onClick = { SystemAccess.openSamsungNeverSleeping(ctx) }) { Text("Спящие приложения Samsung") }
                }
            }

            SectionCard("5. Модель распознавания речи") {
                ModelPicker(
                    models = app.models,
                    choices = WhisperModelChoice.entries,
                    selected = settings.whisperModel,
                    onSelect = { c -> app.settings.update { it.copy(whisperModel = c) } },
                )
            }

            SectionCard("6. Языковая модель Qwen") {
                ModelPicker(
                    models = app.models,
                    choices = LlmModelChoice.entries,
                    selected = settings.llmModel,
                    onSelect = { c -> app.settings.update { it.copy(llmModel = c) } },
                    note = "Понимает команды и выбирает действие. Файл ≈5 ГБ: качай по Wi‑Fi, загрузка идёт в фоне " +
                        "и докачивается после обрыва. Первая команда после скачивания готовит модель до минуты, дальше — секунды.",
                )
            }

            SectionCard("7. Без клавиатуры (по желанию)") {
                Text(
                    "• Ярлык «Фотон вкл/выкл» на рабочем столе.\n" +
                        "• Боковая кнопка: Доп. функции → Боковая кнопка → Двойное нажатие → Открыть приложение → «Фотон вкл/выкл».\n" +
                        "• Удержание боковой кнопки или клавиша Galaxy AI: назначь Фотона цифровым помощником.",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                OutlinedButton(onClick = { SystemAccess.openDefaultAssistant(ctx) }) { Text("Цифровой помощник") }
            }

            SectionCard("8. Запасной оверлей (по желанию)") {
                StatusLine(overlayOk, if (overlayOk) "Разрешено «Поверх других приложений»" else "Нужно, только если служба спец. возможностей выключена", optional = true)
                if (!overlayOk) OutlinedButton(onClick = { SystemAccess.openOverlaySettings(ctx) }) { Text("Разрешить") }
            }

            SectionCard("9. Проверка") {
                val active = mode == AssistantController.Mode.ACTIVE
                StatusLine(active, if (active) "Фотон слушает. Скажи «открой ютуб» или «открой настройки блютуза»." else "Нажми ${Hotkey.label(settings.hotkey)} на клавиатуре")
            }

            Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Готово") }
        }
    }
}
