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
import com.foton.assistant.agent.Tool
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
        return listOf(OpenAppTool(index, launcher), OpenSettingsTool(launcher), OpenAppInfoTool(index, launcher), SearchTool(launcher), RememberTool { _, _ -> true })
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
        assertTrue("промпт слишком длинный: ${prefix.length}", prefix.length < 12000)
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
}
