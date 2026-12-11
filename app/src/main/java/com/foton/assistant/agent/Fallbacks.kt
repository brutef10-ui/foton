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

    // Явное вычисление: умножение, деление, степень, корень, проценты (а не «2-3 дня» или даты).
    private val mathExpr = Regex("""\d+(?:[.,]\d+)?\s*[*/×÷^]\s*\d|\d+\s*%\s*от|√|\bx\s*[=^]""")
    private val taskWords = Regex(
        "реши |решить |реши:|задачу|задача:|задачк|вычисли|посчитай|подсчитай|рассчитай|докажи|уравнен|интеграл|" +
            "производн|вероятност|логическ|загадк|головоломк|алгоритм|напиши код|напиши функци|напиши программ|" +
            "напиши скрипт|исправь код|найди ошибку в коде",
    )

    /** Задача, где размышление заметно улучшает ответ (математика, логика, код). */
    fun isTask(command: String): Boolean {
        val c = command.lowercase()
        return mathExpr.containsMatchIn(c) || taskWords.containsMatchIn(c)
    }

    private val playVerb = Regex(
        "^(?:фотон[,\\s]+)?(?:пожалуйста[,\\s]+)?(?:включи|включить|поставь|поставить|запусти|вруби|вруби-ка|воспроизведи|проиграй|хочу посмотреть|хочу послушать|покажи видео)(?!\\p{L})(?:\\s+мне)?\\s*(.*)$",
        RegexOption.IGNORE_CASE,
    )
    private val media = Regex("видео|видос|клип|песн|трек|музык|ролик|серию|сериал|фильм|мульт|стрим|альбом|ютуб|youtube|подкаст")

    /** «включи/поставь …» — просьба запустить видео или музыку (а не, например, Bluetooth). */
    fun wantsPlay(command: String, requireMedia: Boolean): Boolean {
        val m = playVerb.find(command.trim()) ?: return false
        return !requireMedia || media.containsMatchIn(m.groupValues[1].lowercase())
    }

    /** Что искать для «включи видео как варить борщ на ютубе» → «как варить борщ». */
    fun playQuery(command: String): String {
        val rest = playVerb.find(command.trim())?.groupValues?.get(1) ?: command
        return rest.replace(Regex("(?i)\\s*(?:на|в)\\s+(?:ютубе|ютуб|youtube)(?!\\p{L})"), " ")
            .replace(Regex("(?i)^(?:видео|видос|ролик)\\s+"), "")
            .replace(Regex("\\s+"), " ").trim().trimEnd('.', '!', '?')
    }
}
