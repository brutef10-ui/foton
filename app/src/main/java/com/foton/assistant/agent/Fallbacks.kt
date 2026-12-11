package com.foton.assistant.agent

/** Когда стоит размышлять перед ответом и когда ответ модели — «не знаю». */
object Fallbacks {
    private val unsure = listOf(
        "не знаю", "не уверен", "не уверена", "нет информации", "нет данных", "не располагаю", "мне неизвестно",
        "не могу сказать", "затрудняюсь", "не обладаю", "мои знания", "не могу точно", "нет сведений",
        "не нашёл информации", "не нашел информации", "i don't know", "i'm not sure",
    )

    /** Модель честно сказала, что не знает (или увиливает) — пора искать в интернете. */
    fun looksUnsure(text: String): Boolean {
        val t = text.lowercase()
        return t.isBlank() || unsure.any { t.contains(it) }
    }

    private val question = Regex(
        "^(?:фотон[,\\s]+)?(?:а\\s+)?(?:кто|что|чем|где|когда|сколько|какой|какая|какое|какие|каков|почему|зачем|откуда|как|чей|чья|чьё|расскажи|объясни|подскажи|напомни|в каком|в какой|на каком)(?!\\p{L})",
        RegexOption.IGNORE_CASE,
    )

    /** Вопрос о сведениях (а не просьба что-то сделать). */
    fun isQuestion(command: String): Boolean {
        val c = command.trim()
        return c.endsWith("?") || question.containsMatchIn(c) || c.lowercase().contains("кто такой") || c.lowercase().contains("кто такая")
    }

    /** Поисковый запрос из вопроса: без обращения и лишней пунктуации. */
    fun queryOf(command: String): String =
        command.trim().replace(Regex("^фотон[,\\s]+", RegexOption.IGNORE_CASE), "").trimEnd('?', '!', '.').trim()

    private val mathExpr = Regex("""\d+(?:[.,]\d+)?\s*[-+*/×÷^=]\s*\d|\d+\s*%|√""")
    private val taskWords = Regex(
        "реши|решить|решение|задач|вычисл|посчитай|подсчитай|рассчитай|сколько будет|докажи|уравнен|интеграл|" +
            "производн|вероятност|логическ|загадк|головоломк|алгоритм|напиши код|напиши функци|напиши программ|" +
            "исправь код|найди ошибку в коде|оптимизируй|проанализируй|сравни|составь план|распиши план|пошагово",
    )

    /** Задача, где размышление заметно улучшает ответ (математика, логика, код, анализ). */
    fun isTask(command: String): Boolean {
        val c = command.lowercase()
        return mathExpr.containsMatchIn(c) || taskWords.containsMatchIn(c)
    }
}
