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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import android.content.ClipData
import android.content.ClipboardManager
import com.foton.assistant.FotonApp
import com.foton.assistant.claude.ClaudeBridge
import com.foton.assistant.assistant.AssistantController
import com.foton.assistant.core.Hotkey
import com.foton.assistant.core.DraftModelChoice
import com.foton.assistant.core.LlmModelChoice
import com.foton.assistant.service.FotonAccessibilityService
import com.foton.assistant.ui.ModelPicker
import com.foton.assistant.ui.SectionCard
import com.foton.assistant.ui.StatusLine
import com.foton.assistant.ui.rememberResumeTick
import com.foton.assistant.ui.theme.FotonMuted
import kotlinx.coroutines.launch
import com.foton.assistant.util.SystemAccess

@Composable
fun SetupScreen(app: FotonApp, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    val tick = rememberResumeTick() + bump
    val settings by app.settings.state.collectAsState()
    val serviceOn by FotonAccessibilityService.connected.collectAsState()
    val mode by app.controller.mode.collectAsState()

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
            Text("Пройди шаги по порядку. Всё работает на планшете, без интернета.", color = FotonMuted)

            SectionCard("1. Уведомления") {
                StatusLine(notifOk, if (notifOk) "Разрешены" else "Для значка «Фотон активен» и итогов задач")
                if (!notifOk) Button(onClick = { permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Разрешить") }
            }

            SectionCard("2. Служба спец. возможностей") {
                StatusLine(serviceOn, when {
                    serviceOn -> "Работает: перехват ${Hotkey.label(settings.hotkey)}, круг и поле команды поверх экрана"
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

            SectionCard("3. Батарея") {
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

            SectionCard("4. Языковая модель Qwen") {
                ModelPicker(
                    models = app.models,
                    choices = LlmModelChoice.entries,
                    selected = settings.llmModel,
                    onSelect = { c -> app.settings.update { it.copy(llmModel = c) } },
                    note = "Понимает команды и выбирает действие. Файл ≈5 ГБ: качай по Wi‑Fi, загрузка идёт в фоне " +
                        "и докачивается после обрыва. Первая команда после скачивания готовит модель до минуты, дальше — секунды.",
                )
            }

            SectionCard("5. Ускоритель (по желанию, ≈0,64 ГБ)") {
                ModelPicker(
                    models = app.models,
                    choices = DraftModelChoice.entries,
                    selected = DraftModelChoice.QWEN3_06B,
                    onSelect = {},
                    note = "Маленькая модель той же семьи подсказывает слова, Qwen3 8B их проверяет одним проходом. " +
                        "Ответы те же, слово в слово, а приходят обычно в 1,5–2 раза быстрее.",
                )
            }

            SectionCard("6. Контакты (для сообщений)") {
                val contactsOk = remember(tick) { app.controller.contacts.granted() }
                StatusLine(contactsOk, if (contactsOk) "Доступ есть: «напиши Маше в ватсап …»" else "Нужно, чтобы писать людям из контактов", optional = true)
                if (!contactsOk) Button(onClick = { permLauncher.launch(Manifest.permission.READ_CONTACTS) }) { Text("Разрешить") }
            }

            SectionCard("7. Claude (по желанию)") {
                val claudeStatus = remember(tick) { app.controller.claude.status() }
                var check by remember { mutableStateOf<String?>(null) }
                StatusLine(
                    claudeStatus == ClaudeBridge.Status.Ready,
                    when (claudeStatus) {
                        ClaudeBridge.Status.Ready -> "Termux есть, разрешение дано"
                        ClaudeBridge.Status.NoTermux -> "Termux не установлен"
                        ClaudeBridge.Status.NoPermission -> "Нет разрешения на запуск команд в Termux"
                    },
                    optional = true,
                )
                Text(
                    "Фотон советуется с Claude Code в сложных задачах и исследованиях. Под Android готовой сборки нет, " +
                        "поэтому он ставится в маленький Debian внутри Termux (≈1 ГБ, 5–10 минут).\n" +
                        "1. Установи Termux с F-Droid или GitHub (версия из Play Маркета устарела).\n" +
                        "2. «Скопировать команду 1» → вставь в Termux, дождись конца — откроется Debian (строка root@localhost).\n" +
                        "3. «Скопировать команду 2» → вставь туда же — поставится Claude Code и предложит войти: войди в аккаунт, потом /exit, потом exit.\n" +
                        "4. Настройки → Приложения → Termux → Батарея → «Без ограничений».\n" +
                        "5. Нажми «Разрешить» здесь, затем «Проверить».",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("termux", TERMUX_SETUP))
                    }) { Text("Скопировать команду 1") }
                    OutlinedButton(onClick = {
                        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("debian", DEBIAN_SETUP))
                    }) { Text("Скопировать команду 2") }
                    if (claudeStatus == ClaudeBridge.Status.NoPermission) {
                        Button(onClick = { permLauncher.launch(ClaudeBridge.PERMISSION) }) { Text("Разрешить") }
                    }
                    if (claudeStatus == ClaudeBridge.Status.Ready) {
                        Button(onClick = {
                            check = "Проверяю…"
                            scope.launch { check = app.controller.claude.version().fold({ "Работает: $it" }, { "Не работает: ${it.message}" }) }
                        }) { Text("Проверить") }
                    }
                }
                check?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }

            SectionCard("8. Без клавиатуры (по желанию)") {
                Text(
                    "• Ярлык «Фотон вкл/выкл» на рабочем столе.\n" +
                        "• Боковая кнопка: Доп. функции → Боковая кнопка → Двойное нажатие → Открыть приложение → «Фотон вкл/выкл».\n" +
                        "• Удержание боковой кнопки или клавиша Galaxy AI: назначь Фотона цифровым помощником.",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                OutlinedButton(onClick = { SystemAccess.openDefaultAssistant(ctx) }) { Text("Цифровой помощник") }
            }

            SectionCard("9. Запасной оверлей (по желанию)") {
                StatusLine(overlayOk, if (overlayOk) "Разрешено «Поверх других приложений»" else "Нужно, только если служба спец. возможностей выключена", optional = true)
                if (!overlayOk) OutlinedButton(onClick = { SystemAccess.openOverlaySettings(ctx) }) { Text("Разрешить") }
            }

            SectionCard("10. Проверка") {
                val active = mode == AssistantController.Mode.ACTIVE
                StatusLine(active, if (active) "Фотон активен. Напиши в поле у круга «открой ютуб» или «настройки блютуза» и нажми Enter." else "Нажми ${Hotkey.label(settings.hotkey)} на клавиатуре")
            }

            Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Готово") }
        }
    }
}

private const val TERMUX_SETUP =
    "pkg update -y && pkg install -y proot-distro && mkdir -p ~/.termux && " +
        "(grep -q allow-external-apps ~/.termux/termux.properties 2>/dev/null || echo \"allow-external-apps=true\" >> ~/.termux/termux.properties) && " +
        "termux-reload-settings && proot-distro install debian; proot-distro login debian"

private const val DEBIAN_SETUP =
    "apt update && apt install -y curl ca-certificates && curl -fsSL https://claude.ai/install.sh | bash && " +
        "/root/.local/bin/claude --version && /root/.local/bin/claude"
