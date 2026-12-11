package com.foton.assistant

import android.content.ContextWrapper
import com.foton.assistant.actions.AppEntry
import com.foton.assistant.actions.AppIndex
import com.foton.assistant.actions.AppMatcher
import com.foton.assistant.actions.Launcher
import com.foton.assistant.actions.SettingsScreen
import com.foton.assistant.agent.MemoryExtractor
import com.foton.assistant.agent.OpenAppInfoTool
import com.foton.assistant.agent.OpenAppTool
import com.foton.assistant.agent.OpenSettingsTool
import com.foton.assistant.agent.PermissionCategory
import com.foton.assistant.agent.PermissionLevel
import com.foton.assistant.agent.RememberTool
import com.foton.assistant.agent.SearchFallback
import com.foton.assistant.agent.SearchTool
import com.foton.assistant.agent.Fallbacks
import com.foton.assistant.agent.AskClaudeTool
import com.foton.assistant.agent.DeepResearchTool
import com.foton.assistant.agent.OpenChatTool
import com.foton.assistant.agent.PlayVideoTool
import com.foton.assistant.agent.ReadChatTool
import com.foton.assistant.agent.SendInChatTool
import com.foton.assistant.agent.SendMessageTool
import com.foton.assistant.actions.ChatReader
import com.foton.assistant.claude.ClaudeBridge
import com.foton.assistant.contacts.Contact
import com.foton.assistant.contacts.ContactsIndex
import com.foton.assistant.research.Researcher
import com.foton.assistant.agent.ReadScreenTool
import com.foton.assistant.agent.Tool
import com.foton.assistant.agent.WebLookupTool
import com.foton.assistant.net.WebLookup
import com.foton.assistant.agent.ToolCallParser
import com.foton.assistant.core.FotonSettings
import com.foton.assistant.core.PermissionCodec
import com.foton.assistant.llm.QwenPrompt
import com.foton.assistant.llm.QwenPrompt.Turn
import com.foton.assistant.memory.Exchange
import com.foton.assistant.memory.MemoryStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AgentParsingTest {

    private val apps = listOf(
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("YouTube Music", "com.google.android.apps.youtube.music"),
        AppEntry("Telegram", "org.telegram.messenger"),
        AppEntry("Chrome", "com.android.chrome"),
        AppEntry("Камера", "com.sec.android.app.camera"),
        AppEntry("Галерея", "com.sec.android.gallery3d"),
        AppEntry("Мои файлы", "com.sec.android.app.myfiles"),
        AppEntry("Samsung Notes", "com.samsung.android.app.notes"),
        AppEntry("Play Маркет", "com.android.vending"),
        AppEntry("Настройки", "com.android.settings"),
        AppEntry("Termux", "com.termux"),
        AppEntry("WhatsApp", "com.whatsapp"),
        AppEntry("Spotify", "com.spotify.music"),
        AppEntry("Калькулятор", "com.sec.android.app.popupcalculator"),
    )

    private fun pick(q: String) = AppMatcher.find(q, apps)?.app?.label

    @Test
    fun appMatcherHandlesSpokenNames() {
        assertEquals("YouTube", pick("ютуб"))
        assertEquals("YouTube", pick("YouTube"))
        assertEquals("YouTube Music", pick("ютуб музыка"))
        assertEquals("Telegram", pick("телега"))
        assertEquals("Telegram", pick("Телеграм"))
        assertEquals("Chrome", pick("хром"))
        assertEquals("Камера", pick("камеру"))
        assertEquals("Галерея", pick("галерею"))
        assertEquals("Мои файлы", pick("файлы"))
        assertEquals("Samsung Notes", pick("заметки"))
        assertEquals("Play Маркет", pick("плей маркет"))
        assertEquals("Termux", pick("термукс"))
        assertEquals("WhatsApp", pick("ватсап"))
        assertEquals("Spotify", pick("спотифай"))
        assertEquals("Калькулятор", pick("калькулятор"))
        assertNull(pick("фотошоп"))
    }

    @Test
    fun parserReadsQwenToolCalls() {
        val one = ToolCallParser.parse("<tool_call>\n{\"name\": \"open_app\", \"arguments\": {\"name\": \"YouTube\"}}\n</tool_call>")
        assertEquals(1, one.calls.size)
        assertEquals("open_app", one.calls[0].name)
        assertEquals("YouTube", one.calls[0].str("name"))
        assertEquals("", one.text)

        val two = ToolCallParser.parse(
            "<think>\n\n</think>\n\n<tool_call>\n{\"name\": \"open_settings\", \"arguments\": {\"screen\": \"bluetooth\"}}\n</tool_call>\n" +
                "<tool_call>\n{\"name\": \"open_app\", \"arguments\": \"{\\\"name\\\": \\\"Telegram\\\"}\"}\n</tool_call>",
        )
        assertEquals(listOf("open_settings", "open_app"), two.calls.map { it.name })
        assertEquals("Telegram", two.calls[1].str("name"))

        val cut = ToolCallParser.parse("<tool_call>\n{\"name\": \"open_app\", \"arguments\": {\"name\": \"Chrome\"}}")
        assertEquals("Chrome", cut.calls.single().str("name"))

        val text = ToolCallParser.parse("Четыре.")
        assertTrue(text.calls.isEmpty())
        assertEquals("Четыре.", text.text)

        val bare = ToolCallParser.parse("{\"name\": \"open_app\", \"arguments\": {\"name\": \"Камера\"}}")
        assertEquals("Камера", bare.calls.single().str("name"))

        val broken = ToolCallParser.parse("<tool_call>{\"name\": </tool_call>")
        assertEquals(1, broken.malformed)
        assertTrue(broken.calls.isEmpty())
    }


    private fun realTools(): List<Tool> {
        val ctx = ContextWrapper(null)
        val launcher = Launcher(ctx)
        val index = AppIndex(ctx)
        return listOf(
            OpenAppTool(index, launcher), OpenSettingsTool(launcher), OpenAppInfoTool(index, launcher),
            PlayVideoTool(launcher, WebLookup()) { true }, SearchTool(launcher),
            WebLookupTool(WebLookup()), ReadScreenTool { null },
            SendMessageTool(ContactsIndex(ctx), launcher), OpenChatTool(ContactsIndex(ctx), launcher),
            ReadChatTool({ emptyList() }, {}), SendInChatTool(),
            DeepResearchTool({ _, _ -> }, ClaudeBridge(ctx), { PermissionLevel.ASK }, { false }), AskClaudeTool(ClaudeBridge(ctx)),
            RememberTool { _, _ -> true },
        )
    }

    @Test
    fun promptHasToolsAndNonThinkingSuffix() {
        val tools = realTools()
        val prefix = QwenPrompt.systemPrefix(tools)
        assertTrue(prefix.startsWith("<|im_start|>system\n"))
        assertTrue(prefix.endsWith("<|im_end|>\n"))
        val toolsBlock = prefix.substringAfter("<tools>\n").substringBefore("\n</tools>")
        val lines = toolsBlock.lines()
        assertEquals(tools.size, lines.size)
        lines.forEach { JSONObject(it).getJSONObject("function").getString("name") }

        val suffix = QwenPrompt.suffix(listOf(QwenPrompt.Turn.User("открой ютуб")))
        assertEquals("<|im_start|>user\nоткрой ютуб<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n", suffix)

        File("build").mkdirs()
        File("build/system-prompt.txt").writeText(prefix)
        assertTrue("промпт слишком длинный: ${prefix.length}", prefix.length < 11000)
        val thinking = QwenPrompt.suffixThinking(listOf(QwenPrompt.Turn.User("реши 2+2")))
        assertTrue(thinking.endsWith("<|im_start|>assistant\n<think>\n"))
    }

    @Test
    fun historyRendersAsCachedTokens() {
        val ex = Exchange(
            listOf(
                Turn.User("открой ютуб"),
                Turn.Assistant("<tool_call>\n{\"name\": \"open_app\", \"arguments\": {\"name\": \"YouTube\"}}\n</tool_call>"),
                Turn.ToolResponses(listOf("{\"ok\":true}")),
                Turn.Assistant("Открываю YouTube"),
            ),
            "Открываю YouTube", 1L,
        )
        val s = QwenPrompt.suffix(ex.turns + Turn.User("а теперь телегу"))
        // Прошлый ответ — с тем же пустым <think>, что и при генерации (иначе кэш разговора не совпадёт).
        assertTrue(s.startsWith("<|im_start|>user\nоткрой ютуб<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n<tool_call>"))
        assertTrue(s.contains("<|im_start|>user\n<tool_response>\n{\"ok\":true}\n</tool_response><|im_end|>\n"))
        assertTrue(s.endsWith("<|im_start|>user\nа теперь телегу<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"))
        // Сохранение разговора на диск и обратно.
        val back = MemoryStore.decode(MemoryStore.encode(ex))!!
        assertEquals(ex.turns, back.turns)
        assertEquals("открой ютуб", back.userText)

        val block = QwenPrompt.contextBlock(listOf("Отвечай коротко"), listOf("Зовут Артём"))
        assertTrue(block.startsWith("<|im_start|>system\n# Правила"))
        assertTrue(block.contains("- Отвечай коротко\n") && block.contains("- Зовут Артём\n"))
        assertEquals("", QwenPrompt.contextBlock(emptyList(), emptyList()))
    }

    @Test
    fun searchFallbackAndRefusals() {
        val yt = SearchFallback.detect("найди ютуберов про пиксель-арт в ютубе")!!
        assertEquals("youtube", yt.str("where"))
        assertEquals("ютуберов про пиксель-арт", yt.str("query"))
        val web = SearchFallback.detect("Поищи рецепт борща")!!
        assertEquals("web", web.str("where"))
        assertEquals("рецепт борща", web.str("query"))
        assertEquals("maps", SearchFallback.detect("найди кофейню рядом со мной")!!.str("where"))
        assertNull(SearchFallback.detect("открой ютуб"))
        assertTrue(SearchFallback.looksLikeRefusal("Извините, я не могу помочь с этим."))
        assertTrue(!SearchFallback.looksLikeRefusal("Вот несколько каналов: ..."))
    }

    @Test
    fun memoryFactsAndPermissions() {
        val facts = MemoryExtractor.parse("- Зовут Артём\n- Любит пиксель-арт.\nнет\n- Пишет коротко, на «ты»")
        assertEquals(listOf("Зовут Артём", "Любит пиксель-арт", "Пишет коротко, на «ты»"), facts)
        assertTrue(MemoryExtractor.parse("нет").isEmpty())
        assertTrue(MemoryStore.isDuplicate("любит пиксель арт", listOf("Любит пиксель-арт")))
        assertTrue(!MemoryStore.isDuplicate("Зовут Артём", listOf("Любит пиксель-арт")))

        val map = mapOf(PermissionCategory.SEARCH to PermissionLevel.ASK, PermissionCategory.PAYMENTS to PermissionLevel.ALLOW)
        assertEquals(map, PermissionCodec.decode(PermissionCodec.encode(map)))
        assertEquals(PermissionLevel.ALLOW, FotonSettings().permission(PermissionCategory.OPEN_APPS))
        assertEquals(PermissionLevel.DENY, FotonSettings().permission(PermissionCategory.PAYMENTS))
        assertEquals(listOf("Отвечай коротко", "На ты"), FotonSettings(rules = "- Отвечай коротко\n\n  На ты ").ruleList)
    }

    @Test
    fun settingsKeysAreUnique() {
        assertEquals(SettingsScreen.entries.size, SettingsScreen.entries.map { it.key }.toSet().size)
        assertEquals(SettingsScreen.BLUETOOTH, SettingsScreen.byKey(" Bluetooth "))
    }

    @Test
    fun honestyThinkingAndWebParsing() {
        assertTrue(Fallbacks.isTask("реши уравнение x^2 - 4 = 0"))
        assertTrue(Fallbacks.isTask("сколько будет 17*23"))
        assertTrue(!Fallbacks.isTask("открой ютуб"))
        assertTrue(!Fallbacks.isTask("напомни через 2-3 дня"))
        assertTrue(!Fallbacks.isTask("сравни айфон и самсунг"))
        assertTrue(Fallbacks.wantsPlay("включи видео как варить борщ на ютубе", requireMedia = true))
        assertTrue(!Fallbacks.wantsPlay("включи блютуз", requireMedia = true))
        assertTrue(Fallbacks.wantsPlay("поставь Шамана Я русский", requireMedia = false))
        assertEquals("как варить борщ", Fallbacks.playQuery("включи видео как варить борщ на ютубе"))
        assertEquals("клип Шамана", Fallbacks.playQuery("Фотон, поставь мне клип Шамана"))
        val yt = "var ytInitialData = {\"contents\":[{\"adSlotRenderer\":{}},{\"videoRenderer\":{\"videoId\":\"dQw4w9WgXcQ\",\"thumbnail\":{},\"title\":{\"runs\":[{\"text\":\"SHAMAN \\u2014 Я РУССКИЙ\"}]}}}]}"
        val v = WebLookup.parseYouTubeResults(yt)!!
        assertEquals("dQw4w9WgXcQ", v.id)
        assertEquals("SHAMAN — Я РУССКИЙ", v.title)
        assertTrue(Fallbacks.isQuestion("кто такой Шаман"))
        assertTrue(Fallbacks.isQuestion("Фотон, а сколько лет Земле"))
        assertTrue(Fallbacks.isQuestion("это какой-то певец?"))
        assertTrue(!Fallbacks.isQuestion("открой настройки блютуза"))
        assertEquals("кто такой Шаман", Fallbacks.queryOf("Фотон, кто такой Шаман?"))
        assertTrue(Fallbacks.looksUnsure("Я не знаю, кто это."))
        assertTrue(!Fallbacks.looksUnsure("Шаман — российский певец Ярослав Дронов."))

        val html = """
            <div class="result results_links"><h2 class="result__title">
            <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fru.wikipedia.org%2Fwiki%2FShaman&amp;rut=abc">Шаман (певец) — <b>Википедия</b></a></h2>
            <a class="result__snippet" href="x">Ярослав Юрьевич <b>Дронов</b> &mdash; российский певец &amp; композитор.</a></div>
            <div class="result result--ad"><a rel="nofollow" class="result__a" href="https://duckduckgo.com/y.js?ad=1">Реклама</a>
            <a class="result__snippet" href="y">купи</a></div>
            <div class="result"><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fwww.example.com%2Fa">Второй &#x27;результат&#x27;</a>
            <a class="result__snippet" href="z">Текст&nbsp;сниппета</a></div>
        """.trimIndent()
        val hits = WebLookup.parseDuckDuckGo(html)
        assertEquals(2, hits.size)
        assertEquals("Шаман (певец) — Википедия", hits[0].title)
        assertEquals("ru.wikipedia.org", hits[0].domain)
        assertTrue(hits[0].snippet.startsWith("Ярослав Юрьевич Дронов"))
        assertEquals("Второй 'результат'", hits[1].title)
        assertEquals("example.com", hits[1].domain)

        val lite = "<a rel=\"nofollow\" href=\"https://site.ru/x\" class='result-link'>Заголовок</a><td class='result-snippet'>Сниппет</td>"
        assertEquals("site.ru", WebLookup.parseDuckDuckGoLite(lite).single().domain)

        val json = "{\"query\":{\"pages\":{\"2\":{\"title\":\"Б\",\"index\":2,\"extract\":\"второй\"},\"1\":{\"title\":\"Шаман (певец)\",\"index\":1,\"extract\":\"Ярослав Дронов — певец.\"}}}}"
        val arts = WebLookup.parseWikipedia(json)
        assertEquals("Шаман (певец)", arts[0].title)
        val text = WebLookup.compose(WebLookup.Found(arts, hits, emptyList()))
        assertTrue(text.startsWith("Википедия — Шаман (певец): Ярослав Дронов"))
        assertTrue(text.contains("1. Шаман (певец) — Википедия (ru.wikipedia.org)"))
        assertTrue(text.length <= 1800)
    }

    @Test
    fun contactsChatAndResearchParsing() {
        val book = listOf(
            Contact("Мария Иванова", listOf("79990001122")), Contact("Мама", listOf("79990003344")),
            Contact("Сергей Петров", listOf("79995556677")), Contact("Александра", listOf("79991112233")),
        )
        assertEquals("Мария Иванова", ContactsIndex.match("Маше", book)?.name)
        assertEquals("Мама", ContactsIndex.match("маме", book)?.name)
        assertEquals("Сергей Петров", ContactsIndex.match("Сереже", book)?.name)
        assertEquals("Сергей Петров", ContactsIndex.match("Сергею", book)?.name)
        assertEquals("Александра", ContactsIndex.match("Саше", book)?.name)
        assertNull(ContactsIndex.match("Владимиру", book))
        assertEquals("79161234567", ContactsIndex.normalizePhone("8 (916) 123-45-67"))
        assertEquals("79161234567", ContactsIndex.normalizePhone("+7 916 123 45 67"))

        val screen = ChatReader.Box(0, 0, 1000, 2000)
        fun r(l: Int, t: Int, rr: Int, b: Int) = ChatReader.Box(l, t, rr, b)
        val pieces = listOf(
            ChatReader.Piece("Маша", r(150, 60, 400, 120)),
            ChatReader.Piece("в сети", r(150, 120, 300, 160)),
            ChatReader.Piece("Сегодня", r(420, 300, 580, 340)),
            ChatReader.Piece("Привет! Ты где?", r(40, 400, 520, 460)),
            ChatReader.Piece("12:30", r(450, 460, 520, 490)),
            ChatReader.Piece("щас буду, пробки", r(560, 520, 980, 580)),
            ChatReader.Piece("ок жду", r(40, 640, 300, 700)),
            ChatReader.Piece("Сообщение", r(100, 1880, 800, 1960), editable = true),
        )
        val (title, msgs) = ChatReader.parse(pieces, screen)
        assertEquals("Маша", title)
        assertEquals(listOf(false to "Привет! Ты где?", true to "щас буду, пробки", false to "ок жду"), msgs.map { it.mine to it.text })
        val a = listOf(ChatReader.Message(false, "1"), ChatReader.Message(true, "2"), ChatReader.Message(false, "3"))
        val b = listOf(ChatReader.Message(true, "2"), ChatReader.Message(false, "3"), ChatReader.Message(true, "4"))
        assertEquals(listOf("1", "2", "3", "4"), ChatReader.merge(a, b).map { it.text })

        val qs = Researcher.parseQueries("1. кофейня у метро спрос\n- «кофейня конкуренты цены»\nхватит\n2) coffee shop margin")
        assertEquals(listOf("кофейня у метро спрос", "кофейня конкуренты цены", "coffee shop margin"), qs)

        val page = "<html><head><script>var x=1;</script><style>.a{}</style></head><body><nav>Меню Главная</nav>" +
            "<p>Рынок кофеен в России в 2025 году вырос на 12%, средний чек составил 350 рублей по данным аналитиков.</p>" +
            "<p>коротко</p><footer>Подвал сайта с длинным текстом про политику конфиденциальности и куки</footer></body></html>"
        val text = WebLookup.extractText(page, 4000)
        assertTrue(text.startsWith("Рынок кофеен в России"))
        assertTrue(!text.contains("Меню") && !text.contains("var x") && !text.contains("Подвал"))
    }
}
