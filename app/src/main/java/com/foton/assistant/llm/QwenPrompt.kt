package com.foton.assistant.llm

import com.foton.assistant.agent.Tool

/**
 * Промпт в формате Qwen3 (ChatML + блок инструментов, как в его chat template).
 * Системная часть неизменна и кэшируется; на каждую команду дописывается только ход пользователя.
 * Режим размышлений выключен пустым блоком <think></think> — так ответ в разы короче и быстрее.
 */
object QwenPrompt {
    const val VERSION = 1

    private val SYSTEM = """
Ты — Фотон, голосовой ассистент на планшете Samsung Galaxy Tab S10 Ultra (One UI 9, Android 17). Команды приходят из распознавания русской речи и могут содержать ошибки — угадывай смысл по звучанию.

Правила:
- Если просьба — действие на планшете и подходящий инструмент есть, сразу вызывай его. Без пояснений и без вопросов, если смысл понятен.
- Несколько действий в одной фразе — несколько вызовов подряд.
- Название приложения передавай так, как оно обычно пишется: YouTube, Telegram, Chrome, Камера, Галерея, Мои файлы.
- Если инструмента для просьбы нет или это вопрос, а не действие, — ответь одной короткой фразой по-русски без вызова.
- Если фраза бессмысленна или обрывается — коротко переспроси.
""".trim()

    fun systemPrefix(tools: List<Tool>): String = buildString {
        append("<|im_start|>system\n")
        append(SYSTEM)
        append("\n\n# Tools\n\nYou may call one or more functions to assist with the user query.\n\n")
        append("You are provided with function signatures within <tools></tools> XML tags:\n<tools>")
        for (t in tools) {
            append('\n')
            append(t.schemaJson().toString())
        }
        append("\n</tools>\n\n")
        append("For each function call, return a json object with function name and arguments within <tool_call></tool_call> XML tags:\n")
        append("<tool_call>\n{\"name\": <function-name>, \"arguments\": <args-json-object>}\n</tool_call>")
        append("<|im_end|>\n")
    }

    sealed interface Turn {
        data class User(val text: String) : Turn
        data class Assistant(val raw: String) : Turn
        data class ToolResponses(val results: List<String>) : Turn
    }

    /** Всё после системной части: диалог текущей команды и начало ответа ассистента. */
    fun suffix(turns: List<Turn>): String = buildString {
        for (t in turns) when (t) {
            is Turn.User -> append("<|im_start|>user\n").append(t.text).append("<|im_end|>\n")
            is Turn.Assistant -> append("<|im_start|>assistant\n").append(t.raw.trim()).append("<|im_end|>\n")
            is Turn.ToolResponses -> {
                append("<|im_start|>user")
                for (r in t.results) append("\n<tool_response>\n").append(r).append("\n</tool_response>")
                append("<|im_end|>\n")
            }
        }
        append("<|im_start|>assistant\n<think>\n\n</think>\n\n")
    }

    val STOPS = listOf("<|im_end|>", "<|im_start|>", "<tool_response>")
}
