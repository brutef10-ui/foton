package com.foton.assistant.agent

import android.content.Intent
import android.net.Uri
import com.foton.assistant.actions.ChatReader
import com.foton.assistant.actions.Launcher
import com.foton.assistant.actions.UiDriver
import com.foton.assistant.claude.ClaudeBridge
import com.foton.assistant.contacts.Contact
import com.foton.assistant.contacts.ContactsIndex
import com.foton.assistant.service.FotonAccessibilityService

/** Мессенджеры: как открыть чат по номеру. */
enum class Messenger(val key: String, val title: String, val pkg: String?) {
    WHATSAPP("whatsapp", "WhatsApp", "com.whatsapp"),
    TELEGRAM("telegram", "Telegram", "org.telegram.messenger"),
    VIBER("viber", "Viber", "com.viber.voip"),
    SMS("sms", "SMS", null),
    ;

    fun chatIntent(phone: String, text: String?): Intent = when (this) {
        WHATSAPP -> Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$phone" + (text?.let { "&text=${Uri.encode(it)}" } ?: "")))
            .setPackage(pkg)
        TELEGRAM -> Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?phone=$phone")).setPackage(pkg)
        VIBER -> Intent(Intent.ACTION_VIEW, Uri.parse("viber://chat?number=%2B$phone")).setPackage(pkg)
        SMS -> Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:+$phone")).apply { text?.let { putExtra("sms_body", it) } }
    }

    companion object {
        fun of(key: String): Messenger = entries.firstOrNull { it.key == key.trim().lowercase() } ?: WHATSAPP
    }
}

/** Общее: найти контакт (или номер) и открыть чат. */
private class ChatOpener(private val contacts: ContactsIndex, private val launcher: Launcher) {
    sealed interface Opened {
        data class Ok(val who: String, val app: Messenger) : Opened
        data class Fail(val why: String) : Opened
    }

    fun resolve(to: String): Pair<String, String>? {
        ContactsIndex.normalizePhone(to)?.takeIf { to.count { it.isDigit() } >= 7 }?.let { return to to it }
        val c: Contact = contacts.find(to) ?: return null
        return c.name to c.phones.first()
    }

    fun open(to: String, app: Messenger, text: String?): Opened {
        if (!contacts.granted() && to.count { it.isDigit() } < 7) {
            return Opened.Fail("Нет доступа к контактам: Фотон → Мастер настройки → «Контакты»")
        }
        val (who, phone) = resolve(to) ?: return Opened.Fail("Не нашёл контакт «$to»")
        val intent = app.chatIntent(phone, text)
        if (!launcher.start(intent)) {
            if (app == Messenger.WHATSAPP && launcher.start(Intent(intent).setPackage("com.whatsapp.w4b"))) return Opened.Ok(who, app)
            return Opened.Fail("${app.title} не открылся — он установлен?")
        }
        return Opened.Ok(who, app)
    }
}

class SendMessageTool(contacts: ContactsIndex, launcher: Launcher) : Tool {
    private val opener = ChatOpener(contacts, launcher)
    override val name = "send_message"
    override val category = PermissionCategory.MESSAGES
    override val description = "Написать человеку из контактов в мессенджер и отправить."
    override val params = listOf(
        ToolParam("to", "Кому: имя из контактов (Маша, мама, Сергей Петров) или номер"),
        ToolParam("text", "Текст сообщения — так, как написал бы сам пользователь"),
        ToolParam("app", "whatsapp (если не сказано), telegram, viber или sms", enum = Messenger.entries.map { it.key }),
    )

    override fun describe(call: ToolCall): String {
        val who = opener.resolve(call.str("to"))?.first ?: call.str("to")
        return "отправить ${Messenger.of(call.str("app")).title} — $who: «${call.str("text")}»"
    }

    override suspend fun execute(call: ToolCall): ToolResult {
        val text = call.str("text")
        if (text.isEmpty()) return ToolResult(false, "Нечего отправлять")
        val app = Messenger.of(call.str("app"))
        return when (val o = opener.open(call.str("to"), app, text)) {
            is ChatOpener.Opened.Fail -> ToolResult(false, o.why)
            is ChatOpener.Opened.Ok -> {
                val service = FotonAccessibilityService.instance
                    ?: return ToolResult(false, "Открыл чат с ${o.who}, но служба Фотона выключена — нажми «Отправить» сам")
                val err = UiDriver.typeAndSend(service, app.pkg, text)
                if (err == null) ToolResult(true, "Отправил ${o.who} в ${app.title}: «$text»")
                else ToolResult(false, "${o.who}, ${app.title}: $err")
            }
        }
    }
}

class OpenChatTool(contacts: ContactsIndex, launcher: Launcher) : Tool {
    private val opener = ChatOpener(contacts, launcher)
    override val name = "open_chat"
    override val category = PermissionCategory.OPEN_APPS
    override val description = "Открыть чат с человеком (чтобы потом прочитать переписку)."
    override val params = listOf(
        ToolParam("to", "Имя из контактов или номер"),
        ToolParam("app", "whatsapp (если не сказано), telegram, viber или sms", enum = Messenger.entries.map { it.key }),
    )

    override fun describe(call: ToolCall): String = "открыть чат: ${call.str("to")} (${Messenger.of(call.str("app")).title})"

    override suspend fun execute(call: ToolCall): ToolResult {
        val app = Messenger.of(call.str("app"))
        return when (val o = opener.open(call.str("to"), app, null)) {
            is ChatOpener.Opened.Fail -> ToolResult(false, o.why)
            is ChatOpener.Opened.Ok -> {
                FotonAccessibilityService.instance?.let { UiDriver.waitForApp(it, app.pkg) }
                kotlinx.coroutines.delay(800)
                ToolResult(true, "Открыл чат: ${o.who}")
            }
        }
    }
}

/** Прочитать переписку в открытом чате + примеры того, как пишет пользователь. */
class ReadChatTool(
    private val styleSamples: () -> List<String>,
    private val learnStyle: (List<String>) -> Unit,
) : Tool {
    override val name = "read_chat"
    override val category = PermissionCategory.SCREEN
    override val description = "Прочитать переписку в открытом чате (свои и чужие сообщения). Результат вернётся тебе."
    override val params = emptyList<ToolParam>()

    override fun describe(call: ToolCall): String = "читаю переписку"

    override suspend fun execute(call: ToolCall): ToolResult {
        val service = FotonAccessibilityService.instance
            ?: return ToolResult(false, "Служба Фотона выключена — переписку не прочитать", needsFollowUp = true, forModel = "Прочитать не удалось.")
        val chat = ChatReader.read(service)
            ?: return ToolResult(false, "Не вижу открытого чата", needsFollowUp = true, forModel = "Открытого чата на экране нет.")
        learnStyle(chat.messages.filter { it.mine }.map { it.text })
        val samples = styleSamples().takeLast(25)
        val forModel = buildString {
            append(chat.render())
            if (samples.isNotEmpty()) {
                append("\n\nКак пишет пользователь (его настоящие сообщения):\n")
                samples.forEach { append("- ").append(it).append('\n') }
                append("Если отвечаешь за него — пиши так же: длина, регистр, пунктуация, смайлы, словечки, обращение. ")
                append("Отправляй через send_in_chat.")
            }
        }
        return ToolResult(true, "Прочитал переписку: ${chat.title}", needsFollowUp = true, forModel = forModel)
    }
}

/** Вписать и отправить сообщение в открытом сейчас чате. */
class SendInChatTool : Tool {
    override val name = "send_in_chat"
    override val category = PermissionCategory.MESSAGES
    override val description = "Отправить сообщение в чат, открытый на экране."
    override val params = listOf(ToolParam("text", "Текст сообщения в стиле пользователя"))

    override fun describe(call: ToolCall): String = "отправить в открытый чат: «${call.str("text")}»"

    override suspend fun execute(call: ToolCall): ToolResult {
        val text = call.str("text")
        if (text.isEmpty()) return ToolResult(false, "Нечего отправлять")
        val service = FotonAccessibilityService.instance ?: return ToolResult(false, "Служба Фотона выключена")
        val err = UiDriver.typeAndSend(service, UiDriver.appRoot(service)?.packageName?.toString(), text)
        return if (err == null) ToolResult(true, "Отправил: «$text»") else ToolResult(false, err.replaceFirstChar { it.uppercase() })
    }
}

/** Долгое исследование в фоне: отчёт придёт уведомлением и появится в «Исследованиях». */
class DeepResearchTool(
    private val start: (task: String, useClaude: Boolean) -> Unit,
    private val claude: ClaudeBridge,
    private val claudeLevel: () -> PermissionLevel,
    private val ask: suspend (String) -> Boolean,
) : Tool {
    override val name = "deep_research"
    override val category = PermissionCategory.INTERNET
    override val description = "Большое исследование по многим источникам (бизнес, рынок, спрос, конкуренты, покупатели, прибыльность, сравнение). Идёт в фоне 10–30 минут, отчёт придёт уведомлением."
    override val params = listOf(ToolParam("task", "Что исследовать, полностью, например «потенциал кофейни у метро в Казани»"))

    override fun describe(call: ToolCall): String = "исследовать «${call.str("task")}»"

    override suspend fun execute(call: ToolCall): ToolResult {
        val task = call.str("task")
        if (task.isEmpty()) return ToolResult(false, "Не понял, что исследовать")
        val useClaude = claude.status() == ClaudeBridge.Status.Ready && when (claudeLevel()) {
            PermissionLevel.ALLOW -> true
            PermissionLevel.ASK -> ask("Советоваться с Claude по этому исследованию? Заметки и черновик уйдут в Claude Code.")
            PermissionLevel.DENY -> false
        }
        start(task, useClaude)
        return ToolResult(
            true,
            "Начал исследование «$task»" + (if (useClaude) " (с Claude)" else "") +
                ". Это 10–30 минут — пришлю уведомление, отчёт будет в Фотоне → Исследования.",
        )
    }
}

/** Спросить Claude Code (в Termux) — для сложных задач. Ответ показывается как есть. */
class AskClaudeTool(private val claude: ClaudeBridge) : Tool {
    override val name = "ask_claude"
    override val category = PermissionCategory.CLAUDE
    override val description = "Передать сложную задачу или вопрос Claude (сильная модель в облаке) и показать его ответ."
    override val params = listOf(ToolParam("task", "Задача для Claude полностью, с нужным контекстом"))

    override fun describe(call: ToolCall): String = "спросить Claude: «${call.str("task").take(80)}»"

    override suspend fun execute(call: ToolCall): ToolResult {
        val task = call.str("task")
        if (task.isEmpty()) return ToolResult(false, "Пустая задача")
        return claude.ask("$task\n\nОтвечай по-русски, по делу.", allowWeb = true).fold(
            { ToolResult(true, "Claude: $it") },
            { ToolResult(false, "Claude недоступен: ${it.message}") },
        )
    }
}
