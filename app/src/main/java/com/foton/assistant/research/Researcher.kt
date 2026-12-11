package com.foton.assistant.research

import com.foton.assistant.agent.ToolCallParser
import com.foton.assistant.claude.ClaudeBridge
import com.foton.assistant.llm.LlmService
import com.foton.assistant.llm.QwenPrompt
import com.foton.assistant.net.WebLookup
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Долгое исследование: план запросов → поиск → чтение страниц → выписки фактов → видео на YouTube →
 * поиск недостающего → отчёт → (по желанию) проверка и доработка в Claude. Не останавливается,
 * пока не пройдёт все шаги или не выйдет время; каждый шаг модели берёт общий замок, так что
 * команды пользователя между шагами тоже выполняются.
 */
class Researcher(
    private val llm: LlmService,
    private val lock: Mutex,
    private val web: WebLookup,
    private val claude: ClaudeBridge,
    private val ensureModel: suspend () -> Unit,
) {
    data class Note(val n: Int, val title: String, val url: String, val domain: String, val facts: String)

    data class Outcome(val report: String, val sources: Int, val claude: String)

    suspend fun run(task: String, useClaude: Boolean, progress: (String) -> Unit): Outcome {
        val started = System.currentTimeMillis()
        val notes = ArrayList<Note>()
        val visited = HashSet<String>()

        // 1. План.
        progress("Планирую исследование")
        val queries = parseQueries(
            ask(
                "Задача исследования: $task\n\nСоставь 7 разных поисковых запросов для интернета, чтобы оценить это со всех сторон: " +
                    "размер рынка и спрос, конкуренты и их цены, целевая аудитория, отзывы и жалобы покупателей, затраты на запуск, " +
                    "маржинальность и окупаемость, риски и тренды. Пиши как в поисковик, по-русски (1–2 можно по-английски). " +
                    "Ответ — только запросы, каждый с новой строки. Не вызывай инструменты.",
                220,
            ),
        ).ifEmpty { defaultQueries(task) }

        // 2. Поиск и чтение источников.
        suspend fun investigate(qs: List<String>, pagesPerQuery: Int) {
            for ((i, q) in qs.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (overTime(started) || notes.size >= MAX_NOTES) return
                progress("Ищу (${i + 1}/${qs.size}): $q")
                val hits = web.search(q).filter { h -> h.domain.isNotEmpty() && visited.add(h.url) }
                var read = 0
                for (h in hits) {
                    if (read >= pagesPerQuery || notes.size >= MAX_NOTES || overTime(started)) break
                    if (h.domain.contains("youtube.com")) continue
                    progress("Читаю ${h.domain}")
                    val text = web.fetchPage(h.url) ?: h.snippet.takeIf { it.length > 80 } ?: continue
                    progress("Выписываю факты: ${h.domain}")
                    val facts = ask(
                        "Задача: $task\nИсточник: ${h.title} (${h.domain})\nТекст:\n${text.take(3500)}\n\n" +
                            "Выпиши 3–6 фактов из текста, важных для задачи: цифры, цены, объёмы спроса, конкуренты, мнения покупателей, " +
                            "затраты, тренды. Каждый факт — строкой с «- ». Только то, что есть в тексте. Если ничего полезного — «нет». " +
                            "Не вызывай инструменты.",
                        260,
                    ).lines().map { it.trim() }.filter { it.startsWith("-") || it.startsWith("•") }.joinToString("\n")
                    read++
                    if (facts.isNotBlank()) notes += Note(notes.size + 1, h.title, h.url, h.domain, facts)
                }
            }
        }
        investigate(queries, pagesPerQuery = 2)

        // 3. Видео: что снимают и сколько смотрят — сигнал спроса.
        currentCoroutineContext().ensureActive()
        progress("Смотрю, что о теме снимают на YouTube")
        val videos = web.youtubeSearch(task, 10)
        val videoText = videos.joinToString("\n") { v ->
            "- ${v.title}" + (if (v.views.isNotEmpty()) " — ${v.views}" else "") + (if (v.channel.isNotEmpty()) " (${v.channel})" else "")
        }

        // 4. Чего не хватает — ещё один круг поиска.
        if (!overTime(started) && notes.size < MAX_NOTES) {
            progress("Проверяю, чего не хватает")
            val gaps = parseQueries(
                ask(
                    "Задача: $task\nЧто уже найдено:\n${notesText(notes, 3000)}\n\nКаких данных не хватает, чтобы оценить спрос, " +
                        "покупателей и прибыльность? Дай до 3 новых поисковых запросов, каждый с новой строки. Если всего хватает — «хватит». " +
                        "Не вызывай инструменты.",
                    150,
                ),
            ).take(3)
            if (gaps.isNotEmpty()) investigate(gaps, pagesPerQuery = 1)
        }

        // 5. Отчёт.
        currentCoroutineContext().ensureActive()
        progress("Пишу отчёт по ${notes.size} источникам")
        val draft = ask(
            "Задача: $task\n\nЗаметки из источников (номер — ссылка на источник):\n${notesText(notes, 5000)}\n\n" +
                (if (videoText.isNotEmpty()) "Видео на YouTube по теме (название — просмотры):\n${videoText.take(1200)}\n\n" else "") +
                "Напиши отчёт по-русски:\n1. Суть и спрос\n2. Рынок и конкуренты\n3. Покупатели: кто, что хвалят и за что ругают\n" +
                "4. Экономика: вложения на старт, цена, себестоимость, оценка выручки и прибыли в месяц, окупаемость\n5. Риски\n" +
                "6. Вывод: стоит ли запускать и потенциал по шкале 1–10.\nЦифры бери из заметок со ссылкой [номер]; свои расчёты помечай «оценка». " +
                "Не выдумывай. Не вызывай инструменты.",
            1100,
        )
        val sources = notes.joinToString("\n") { "[${it.n}] ${it.title} — ${it.url}" }
        var report = draft.trim() + if (sources.isNotEmpty()) "\n\nИсточники:\n$sources" else ""

        // 6. Совет с Claude: проверить расчёты, дополнить (с доступом к поиску), выдать финальную версию.
        var claudeStatus = ""
        if (useClaude) {
            progress("Советуюсь с Claude (может занять несколько минут)")
            val prompt = "Ты бизнес-аналитик. Пользователь просит: $task\n\nЛокальная модель на планшете собрала заметки из источников " +
                "и написала черновик отчёта. Проверь логику и расчёты, найди ошибки, дополни упущенное (можешь искать в интернете), " +
                "и выдай финальный отчёт по-русски: спрос, рынок и конкуренты, покупатели, экономика (вложения, выручка, прибыль, " +
                "окупаемость) с допущениями, риски, вывод с оценкой потенциала 1–10 и что проверить перед запуском. Коротко и по делу.\n\n" +
                "ЗАМЕТКИ:\n${notesText(notes, 12000)}\n\nВИДЕО:\n$videoText\n\nЧЕРНОВИК:\n$draft"
            val r = claude.ask(prompt, allowWeb = true)
            r.onSuccess { answer ->
                if (answer.isNotBlank()) {
                    report = "## Итог (проверил и дополнил Claude)\n\n$answer\n\n---\n## Черновик Фотона\n\n$report"
                    claudeStatus = "проверил и дополнил отчёт"
                }
            }.onFailure { claudeStatus = "не получилось: ${it.message}" }
        }
        return Outcome(report, notes.size, claudeStatus)
    }

    private suspend fun ask(prompt: String, maxTokens: Int): String = lock.withLock {
        ensureModel()
        val gen = llm.generate(QwenPrompt.suffix(listOf(QwenPrompt.Turn.User(prompt))), maxTokens, QwenPrompt.STOPS)
        ToolCallParser.parse(gen.text).text.trim()
    }

    private fun overTime(started: Long) = System.currentTimeMillis() - started > MAX_MS

    companion object {
        const val MAX_NOTES = 14
        const val MAX_MS = 30 * 60_000L

        fun parseQueries(text: String): List<String> = text.lines()
            .map { it.trim().trimStart('-', '•', '*', ' ').replace(Regex("^\\d+[.)]\\s*"), "").trim().trim('"', '«', '»') }
            .filter { it.length in 4..120 && !it.equals("хватит", ignoreCase = true) && !it.endsWith(":") }
            .distinct()
            .take(8)

        fun defaultQueries(task: String): List<String> = listOf(
            "$task спрос рынок", "$task конкуренты цены", "$task отзывы покупателей", "$task затраты на запуск",
            "$task окупаемость прибыль", "$task риски тренды",
        )

        fun notesText(notes: List<Note>, maxChars: Int): String {
            val sb = StringBuilder()
            for (n in notes) {
                val block = "[${n.n}] ${n.domain}: ${n.title}\n${n.facts}\n"
                if (sb.length + block.length > maxChars) break
                sb.append(block)
            }
            return sb.toString().trim()
        }
    }
}
