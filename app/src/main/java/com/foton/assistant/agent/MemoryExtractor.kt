package com.foton.assistant.agent

import com.foton.assistant.llm.LlmService
import com.foton.assistant.llm.QwenPrompt
import com.foton.assistant.memory.Exchange

/**
 * Разбор разговора на устойчивые факты о пользователе (имя, интересы, стиль общения, предпочтения).
 * Запускается, когда Фотон засыпает: одна короткая генерация, пока модель ещё в памяти.
 */
object MemoryExtractor {

    fun prompt(exchanges: List<Exchange>, known: List<String>): String = buildString {
        append("Ниже фрагмент разговора с пользователем. Выпиши НОВЫЕ устойчивые факты о пользователе, которые пригодятся в будущих разговорах: ")
        append("как его зовут, чем занимается, интересы и увлечения, вкусы и предпочтения, планы, манера общения и стиль речи ")
        append("(например: пишет коротко, на «ты», с юмором, матом, без смайликов). ")
        append("Не выписывай разовые команды («открыл YouTube»), догадки и то, что уже известно. Не вызывай инструменты.\n\n")
        if (known.isNotEmpty()) {
            append("Уже известно:\n")
            known.forEach { append("- ").append(it).append('\n') }
            append('\n')
        }
        append("Разговор:\n")
        var size = 0
        for (e in exchanges.takeLast(16)) {
            val line = "Пользователь: ${e.userText}\nФотон: ${e.reply.take(300)}\n"
            if (size + line.length > 5000) break
            append(line)
            size += line.length
        }
        append("\nОтвет: каждый факт отдельной строкой, начиная с «- », не длиннее 15 слов, от третьего лица. ")
        append("Если новых фактов нет — напиши «нет».")
    }

    /** Факты из ответа модели: строки «- …» и, на всякий случай, вызовы remember. */
    fun parse(answer: String): List<String> {
        val parsed = ToolCallParser.parse(answer)
        val fromCalls = parsed.calls.filter { it.name == "remember" }.map { it.str("fact") }
        val fromLines = parsed.text.lines()
            .map { it.trim() }
            .filter { it.startsWith("-") || it.startsWith("•") || it.startsWith("*") }
            .map { it.trimStart('-', '•', '*', ' ').trim() }
        return (fromCalls + fromLines)
            .map { it.trim().trimEnd('.') }
            .filter { it.length in 3..160 && !it.equals("нет", ignoreCase = true) }
            .distinct()
    }

    suspend fun extract(llm: LlmService, exchanges: List<Exchange>, known: List<String>): List<String> {
        if (exchanges.isEmpty()) return emptyList()
        val suffix = QwenPrompt.suffix(listOf(QwenPrompt.Turn.User(prompt(exchanges, known))))
        val gen = llm.generate(suffix, 220, QwenPrompt.STOPS)
        return parse(gen.text)
    }
}
