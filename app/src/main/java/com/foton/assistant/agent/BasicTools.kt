package com.foton.assistant.agent

import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.foton.assistant.actions.AppIndex
import com.foton.assistant.actions.AppMatcher
import com.foton.assistant.actions.Launcher
import com.foton.assistant.actions.SettingsScreen
import com.foton.assistant.memory.Fact

class OpenAppTool(private val index: AppIndex, private val launcher: Launcher) : Tool {
    override val name = "open_app"
    override val category = PermissionCategory.OPEN_APPS
    override val description = "Открыть приложение."
    override val params = listOf(ToolParam("name", "Название как пишется: YouTube, Telegram, Chrome, Камера, Мои файлы"))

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
    override val category = PermissionCategory.OPEN_SETTINGS
    override val description = "Открыть экран системных настроек (только открыть)."
    override val params = listOf(
        ToolParam(
            "screen",
            "display — яркость, тема, шрифт; sound — громкость; security — блокировка, отпечаток; storage — память; остальные — по названию",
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
    override val category = PermissionCategory.OPEN_SETTINGS
    override val description = "Открыть настройки конкретного приложения: разрешения, уведомления, остановка, удаление."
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

/** Поиск: открывает результаты в YouTube, браузере, Play Маркете или на картах. */
class SearchTool(private val launcher: Launcher) : Tool {
    enum class Where(val key: String, val title: String) {
        YOUTUBE("youtube", "YouTube"),
        WEB("web", "интернет"),
        PLAY("play_store", "Play Маркет"),
        MAPS("maps", "карты"),
    }

    override val name = "search"
    override val category = PermissionCategory.SEARCH
    override val description = "Открыть список результатов поиска, чтобы пользователь посмотрел сам."
    override val params = listOf(
        ToolParam("where", "youtube — видео, каналы; web — сайты; play_store — приложения; maps — места", enum = Where.entries.map { it.key }),
        ToolParam("query", "Поисковый запрос"),
    )

    private fun where(call: ToolCall) = Where.entries.firstOrNull { it.key == call.str("where").lowercase() } ?: Where.WEB

    override fun describe(call: ToolCall): String = "искать «${call.str("query")}» — ${where(call).title}"

    override suspend fun execute(call: ToolCall): ToolResult {
        val q = call.str("query")
        if (q.isEmpty()) return ToolResult(false, "Не понял, что искать")
        val w = where(call)
        val enc = Uri.encode(q)
        val attempts: List<Intent> = when (w) {
            Where.YOUTUBE -> listOf(
                Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", q),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$enc")),
            )
            Where.WEB -> listOf(
                Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$enc")),
            )
            Where.PLAY -> listOf(
                Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$enc")),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=$enc")),
            )
            Where.MAPS -> listOf(
                Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$enc")),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/$enc")),
            )
        }
        for (intent in attempts) {
            if (launcher.start(intent)) return ToolResult(true, "Ищу «$q» — ${w.title}")
        }
        return ToolResult(false, "Нечем открыть поиск: ${w.title}")
    }
}

/** Запомнить факт о пользователе (имя, интересы, стиль общения, просьбы «запомни»). */
class RememberTool(private val add: (String, Fact.Source) -> Boolean) : Tool {
    override val name = "remember"
    override val category = PermissionCategory.MEMORY
    override val description = "Запомнить факт о пользователе: имя, интересы, вкусы, как с ним общаться."
    override val params = listOf(ToolParam("fact", "Короткий факт, например «Зовут Артём», «Любит пиксель-арт»"))

    override fun describe(call: ToolCall): String = "запомнить: ${call.str("fact")}"

    override suspend fun execute(call: ToolCall): ToolResult {
        val fact = call.str("fact")
        if (fact.isEmpty()) return ToolResult(false, "Нечего запоминать")
        val added = add(fact, Fact.Source.TOOL)
        return ToolResult(true, if (added) "Запомнил: $fact" else "Это я уже знаю")
    }
}

/** Найти сведения в интернете и вернуть их модели, чтобы она ответила по ним (а не выдумывала). */
class WebLookupTool(private val web: com.foton.assistant.net.WebLookup) : Tool {
    override val name = "web_lookup"
    override val category = PermissionCategory.INTERNET
    override val description = "Найти сведения в интернете для ответа (кто это, что за песня, новости, факты). Результат вернётся тебе."
    override val params = listOf(ToolParam("query", "Короткий поисковый запрос"))

    override fun describe(call: ToolCall): String = "ищу в интернете «${call.str("query")}»"

    override suspend fun execute(call: ToolCall): ToolResult {
        val q = call.str("query")
        if (q.isEmpty()) return ToolResult(false, "Не понял, что искать", needsFollowUp = true, forModel = "Пустой запрос.")
        val found = web.lookup(q)
        if (found.isEmpty) {
            val why = if (found.errors.isNotEmpty()) "Поиск не удался (${found.errors.joinToString("; ")})." else "Ничего не найдено."
            return ToolResult(
                false, why, needsFollowUp = true,
                forModel = "$why Если точно не знаешь ответа — так и скажи, не выдумывай.",
            )
        }
        val sources = (found.articles.map { "Википедия" } + found.hits.map { it.domain }).filter { it.isNotEmpty() }.distinct().take(3)
        return ToolResult(
            true, "Нашёл в интернете", needsFollowUp = true,
            forModel = com.foton.assistant.net.WebLookup.compose(found) +
                "\n\nОтветь по этим данным коротко, своими словами. Чего в них нет — не придумывай.",
            sources = sources,
        )
    }
}

/** Прочитать текст открытого приложения: чтобы ответить про то, что на экране. */
class ReadScreenTool(private val read: suspend () -> String?) : Tool {
    override val name = "read_screen"
    override val category = PermissionCategory.SCREEN
    override val description = "Прочитать текст на экране (открытое приложение). Результат вернётся тебе."
    override val params = emptyList<ToolParam>()

    override fun describe(call: ToolCall): String = "смотрю на экран"

    override suspend fun execute(call: ToolCall): ToolResult {
        val text = read()
            ?: return ToolResult(
                false, "Не вижу экран: включи службу Фотона", needsFollowUp = true,
                forModel = "Экран прочитать не удалось. Скажи об этом пользователю.",
            )
        return ToolResult(true, "Смотрю на экран", needsFollowUp = true, forModel = "Сейчас на экране:\n$text")
    }
}

/** Включить конкретное видео: найти первое подходящее на YouTube и открыть его — оно сразу играет. */
class PlayVideoTool(
    private val launcher: Launcher,
    private val web: com.foton.assistant.net.WebLookup,
    private val internetAllowed: () -> Boolean,
) : Tool {
    override val name = "play_video"
    override val category = PermissionCategory.SEARCH
    override val description = "Включить видео, клип, песню или трек на YouTube (найдёт и запустит)."
    override val params = listOf(ToolParam("query", "Что включить, например «Шаман Я русский клип»"))

    override fun describe(call: ToolCall): String = "включаю «${call.str("query")}»"

    override suspend fun execute(call: ToolCall): ToolResult {
        val q = call.str("query")
        if (q.isEmpty()) return ToolResult(false, "Не понял, что включить")
        val video = if (internetAllowed()) runCatching { web.firstYouTubeVideo(q) }.getOrNull() else null
        if (video != null) {
            val app = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:${video.id}")).setPackage(YOUTUBE)
            val site = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${video.id}"))
            if (launcher.start(app) || launcher.start(site)) {
                return ToolResult(true, "Включаю: ${video.title.ifEmpty { q }}")
            }
        }
        // Не нашли точное видео — хотя бы поиск в YouTube.
        val search = Intent(Intent.ACTION_SEARCH).setPackage(YOUTUBE).putExtra("query", q)
        val searchSite = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}"))
        return if (launcher.start(search) || launcher.start(searchSite)) {
            ToolResult(true, if (internetAllowed()) "Точное видео не нашёл — открыл поиск «$q» в YouTube" else "Интернет запрещён в разрешениях — открыл поиск «$q» в YouTube")
        } else {
            ToolResult(false, "Не удалось открыть YouTube")
        }
    }

    companion object {
        const val YOUTUBE = "com.google.android.youtube"
    }
}
