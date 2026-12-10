package com.foton.assistant.agent

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.foton.assistant.actions.AppIndex
import com.foton.assistant.actions.AppMatcher
import com.foton.assistant.actions.Launcher
import com.foton.assistant.actions.SettingsScreen

class OpenAppTool(private val index: AppIndex, private val launcher: Launcher) : Tool {
    override val name = "open_app"
    override val description = "Открыть установленное приложение по названию."
    override val params = listOf(ToolParam("name", "Название приложения, например YouTube, Telegram, Камера"))

    override fun describe(call: ToolCall): String {
        val q = call.str("name")
        val m = AppMatcher.find(q, index.apps())
        return if (m != null) "открыть «${m.app.label}» (${m.app.packageName})" else "открыть «$q» — не найдено"
    }

    override suspend fun execute(call: ToolCall): ToolResult {
        val query = call.str("name")
        if (query.isEmpty()) return ToolResult(false, "Не понял, какое приложение открыть")
        var match = AppMatcher.find(query, index.apps())
        if (match == null) match = AppMatcher.find(query, index.apps(forceRefresh = true))
        if (match == null) {
            val near = AppMatcher.rank(query, index.apps()).take(2).joinToString(", ") { it.app.label }
            return ToolResult(false, "Не нашёл приложение «$query»" + if (near.isNotEmpty()) ". Похожие: $near" else "")
        }
        val intent = index.launchIntent(match.app) ?: return ToolResult(false, "«${match.app.label}» нельзя открыть")
        return if (launcher.start(intent)) ToolResult(true, "Открываю ${match.app.label}")
        else ToolResult(false, "Система не дала открыть ${match.app.label}")
    }
}

class OpenSettingsTool(private val launcher: Launcher) : Tool {
    override val name = "open_settings"
    override val description = "Открыть экран системных настроек. Только открывает экран, ничего не меняет."
    override val params = listOf(
        ToolParam(
            "screen",
            "Какой экран: " + SettingsScreen.entries.joinToString("; ") { "${it.key} — ${it.hint}" },
            enum = SettingsScreen.entries.map { it.key },
        ),
    )

    override fun describe(call: ToolCall): String {
        val s = SettingsScreen.byKey(call.str("screen"))
        return if (s != null) "открыть настройки: ${s.title}" else "неизвестный экран «${call.str("screen")}»"
    }

    override suspend fun execute(call: ToolCall): ToolResult {
        val screen = SettingsScreen.byKey(call.str("screen")) ?: SettingsScreen.MAIN
        // Не все экраны есть в One UI: пробуем интенты от точного к запасному, пока какой-то не откроется.
        for ((i, action) in screen.actions.withIndex()) {
            if (launcher.start(Intent(action))) {
                val exact = i == 0
                return ToolResult(true, if (exact) "Открываю: ${screen.title}" else "Открываю ближайший раздел к «${screen.title}»")
            }
        }
        launcher.start(Intent(Settings.ACTION_SETTINGS))
        return ToolResult(false, "Прямого перехода в «${screen.title}» нет, открыл главные настройки")
    }
}

class OpenAppInfoTool(private val index: AppIndex, private val launcher: Launcher) : Tool {
    override val name = "open_app_info"
    override val description = "Открыть страницу «О приложении» в настройках: разрешения, уведомления, память, остановка, удаление конкретного приложения."
    override val params = listOf(ToolParam("name", "Название приложения"))

    override fun describe(call: ToolCall): String {
        val m = AppMatcher.find(call.str("name"), index.apps())
        return if (m != null) "сведения о приложении «${m.app.label}»" else "сведения о «${call.str("name")}» — не найдено"
    }

    override suspend fun execute(call: ToolCall): ToolResult {
        val query = call.str("name")
        val match = AppMatcher.find(query, index.apps(forceRefresh = true))
            ?: return ToolResult(false, "Не нашёл приложение «$query»")
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${match.app.packageName}"))
        return if (launcher.start(intent)) ToolResult(true, "Открываю сведения о ${match.app.label}")
        else ToolResult(false, "Не удалось открыть сведения о ${match.app.label}")
    }
}
