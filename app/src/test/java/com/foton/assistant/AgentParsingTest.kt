package com.foton.assistant

import com.foton.assistant.actions.AppEntry
import com.foton.assistant.actions.AppMatcher
import com.foton.assistant.actions.SettingsScreen
import com.foton.assistant.agent.Tool
import com.foton.assistant.agent.ToolCall
import com.foton.assistant.agent.ToolCallParser
import com.foton.assistant.agent.ToolParam
import com.foton.assistant.agent.ToolResult
import com.foton.assistant.llm.QwenPrompt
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

    private class FakeTool(override val name: String, override val params: List<ToolParam>) : Tool {
        override val description = "тест"
        override suspend fun execute(call: ToolCall) = ToolResult(true, "ok")
    }

    @Test
    fun promptHasToolsAndNonThinkingSuffix() {
        val tools = listOf(
            FakeTool("open_app", listOf(ToolParam("name", "Название приложения"))),
            FakeTool(
                "open_settings",
                listOf(
                    ToolParam(
                        "screen",
                        "Какой экран: " + SettingsScreen.entries.joinToString("; ") { "${it.key} — ${it.hint}" },
                        enum = SettingsScreen.entries.map { it.key },
                    ),
                ),
            ),
        )
        val prefix = QwenPrompt.systemPrefix(tools)
        assertTrue(prefix.startsWith("<|im_start|>system\n"))
        assertTrue(prefix.endsWith("<|im_end|>\n"))
        val toolsBlock = prefix.substringAfter("<tools>\n").substringBefore("\n</tools>")
        val lines = toolsBlock.lines()
        assertEquals(2, lines.size)
        lines.forEach { JSONObject(it).getJSONObject("function").getString("name") }

        val suffix = QwenPrompt.suffix(listOf(QwenPrompt.Turn.User("открой ютуб")))
        assertEquals("<|im_start|>user\nоткрой ютуб<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n", suffix)

        // Грубая оценка длины системного промпта (рус. текст ≈ 3 символа на токен у Qwen).
        File("build").mkdirs()
        File("build/system-prompt.txt").writeText(prefix)
        assertTrue("промпт слишком длинный: ${prefix.length}", prefix.length < 9000)
    }

    @Test
    fun settingsKeysAreUnique() {
        assertEquals(SettingsScreen.entries.size, SettingsScreen.entries.map { it.key }.toSet().size)
        assertEquals(SettingsScreen.BLUETOOTH, SettingsScreen.byKey(" Bluetooth "))
    }
}
