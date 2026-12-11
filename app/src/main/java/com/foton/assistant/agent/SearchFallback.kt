package com.foton.assistant.agent

import org.json.JSONObject

/**
 * Страховка от отказов модели: если на явную просьбу «найди …» модель ответила отказом
 * вместо вызова поиска, поиск выполняется кодом.
 */
object SearchFallback {
    private val verb = Regex(
        "^(?:фотон[,\\s]+)?(?:пожалуйста[,\\s]+)?(найди|найти|поищи|поискать|ищи|искать|покажи|загугли|погугли|глянь|посмотри)(?:\\s+мне)?\\s+(.+)$",
        RegexOption.IGNORE_CASE,
    )
    private val wherePhrases = Regex(
        "\\s*(?:в|на|через)\\s+(?:ютубе|ютуб|youtube|интернете|интернет|гугле|google|браузере|картах|карте|плей\\s*маркете|play\\s*маркете|маркете)(?!\\p{L})",
        RegexOption.IGNORE_CASE,
    )

    private val refusal = listOf(
        "не могу", "не в состоянии", "не имею возможности", "не могу помочь", "к сожалению", "извините",
        "не предназначен", "не поддерживаю", "не буду", "не стану", "неэтично", "не допускается", "не разрешено",
        "i can't", "i cannot", "i'm sorry", "sorry",
    )

    /** Вызов search для команды «найди …», или null, если это не просьба о поиске. */
    fun detect(command: String): ToolCall? {
        val m = verb.find(command.trim()) ?: return null
        val rest = m.groupValues[2].trim()
        val low = rest.lowercase()
        val where = when {
            Regex("ютуб|youtube|видео|ролик|канал|блогер|ютубер|стрим|клип").containsMatchIn(low) -> "youtube"
            Regex("на карт|где находится|рядом со мной|поблизости|адрес").containsMatchIn(low) -> "maps"
            Regex("плей\\s*маркет|play\\s*маркет|в маркете").containsMatchIn(low) -> "play_store"
            else -> "web"
        }
        val query = rest.replace(wherePhrases, " ").replace(Regex("\\s+"), " ").trim().trimEnd('.', '!', '?')
        if (query.length < 2) return null
        return ToolCall("search", JSONObject().put("where", where).put("query", query))
    }

    fun looksLikeRefusal(text: String): Boolean {
        val t = text.lowercase()
        return t.isBlank() || refusal.any { t.contains(it) }
    }
}
