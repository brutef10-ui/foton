package com.foton.assistant.agent

import com.foton.assistant.llm.LlmService
import com.foton.assistant.llm.QwenPrompt
import com.foton.assistant.llm.QwenPrompt.Turn
import com.foton.assistant.memory.Exchange
import com.foton.llama.GenStats
import com.foton.llama.TextListener
import org.json.JSONObject

/** Одно действие команды: что вызвала модель и чем кончилось. */
data class AgentStep(val call: ToolCall, val description: String, val result: ToolResult)

data class AgentResult(
    /** Ответ пользователю (текст у поля). */
    val reply: String,
    val ok: Boolean,
    val steps: List<AgentStep>,
    /** Сырые ответы модели по раундам (для экрана проверки). */
    val raw: List<String>,
    val stats: List<GenStats>,
    /** Этот обмен целиком — для памяти разговора. */
    val exchange: Exchange,
    /** Сколько самых старых обменов не влезло в контекст и было отброшено. */
    val droppedHistory: Int,
) {
    val promptTokens: Int get() = stats.sumOf { it.promptTokens }
    val genTokens: Int get() = stats.sumOf { it.genTokens }
    val llmMs: Long get() = stats.sumOf { it.promptMs + it.genMs }.toLong()
}

/**
 * Команда → Qwen (с историей разговора) → вызовы инструментов → результат.
 * Разрешения проверяет код (PermissionGate): «Спрашивать» — подтверждение у пользователя,
 * «Запрещено» — отказ без выполнения. Если инструменту нужен ответ для следующего шага — до [MAX_ROUNDS] раундов.
 */
class Agent(private val llm: LlmService, val registry: ToolRegistry, private val gate: PermissionGate) {

    val systemPrefix: String by lazy { QwenPrompt.systemPrefix(registry.tools) }

    suspend fun run(
        command: String,
        history: List<Exchange> = emptyList(),
        dryRun: Boolean = false,
        confirm: suspend (String) -> Boolean = { true },
        onPartial: ((String) -> Unit)? = null,
    ): AgentResult {
        var past = history
        var dropped = 0
        val turns = mutableListOf<Turn>(Turn.User(command.trim()))
        val steps = ArrayList<AgentStep>()
        val raw = ArrayList<String>()
        val stats = ArrayList<GenStats>()
        val listener = onPartial?.let { cb ->
            TextListener { text ->
                val visible = text.substringBefore("<tool_call>").trim()
                if (visible.isNotEmpty() && !visible.startsWith("<")) cb(visible)
            }
        }

        fun result(reply: String, ok: Boolean): AgentResult =
            AgentResult(reply, ok, steps, raw, stats, Exchange(turns.toList(), reply, System.currentTimeMillis()), dropped)

        repeat(MAX_ROUNDS) { round ->
            // Разговор должен влезть в контекст вместе с ответом: старое отбрасываем половинами,
            // чтобы обрезка случалась редко (после неё кэш разговора считается заново).
            var suffix = QwenPrompt.suffix(past.flatMap { it.turns } + turns)
            while (past.isNotEmpty() && llm.prefixTokens + llm.tokenCount(suffix) + MAX_TOKENS + 64 > llm.nCtx) {
                val cut = (past.size + 1) / 2
                past = past.drop(cut)
                dropped += cut
                suffix = QwenPrompt.suffix(past.flatMap { it.turns } + turns)
            }

            val gen = llm.generate(suffix, MAX_TOKENS, QwenPrompt.STOPS, listener)
            raw += gen.text
            stats += gen.stats
            val parsed = ToolCallParser.parse(gen.text)
            turns += Turn.Assistant(gen.text)

            if (parsed.calls.isEmpty() && round == 0 && SearchFallback.looksLikeRefusal(parsed.text)) {
                val call = SearchFallback.detect(command)
                if (call != null) {
                    // В истории разговора отказ заменяется вызовом поиска — модель не «учится» отказывать.
                    turns[turns.lastIndex] = Turn.Assistant(
                        "<tool_call>\n" + JSONObject().put("name", call.name).put("arguments", call.arguments) + "\n</tool_call>",
                    )
                    val step = execute(call, dryRun, confirm)
                    steps += step
                    turns += Turn.ToolResponses(listOf(JSONObject().put("name", call.name).put("ok", step.result.ok).put("result", step.result.message).toString()))
                    turns += Turn.Assistant(step.result.message)
                    return result(step.result.message, step.result.ok)
                }
            }
            if (parsed.calls.isEmpty()) {
                val text = parsed.text.ifBlank {
                    if (parsed.malformed > 0) "Не разобрал ответ модели" else "Не понял команду"
                }
                val ok = parsed.malformed == 0 && parsed.text.isNotBlank()
                return result(if (round == 0) text else summarize(steps, text), ok || steps.any { it.result.ok })
            }

            val results = ArrayList<String>()
            var followUp = false
            for (call in parsed.calls.take(MAX_CALLS)) {
                val step = execute(call, dryRun, confirm)
                steps += step
                followUp = followUp || step.result.needsFollowUp
                results += JSONObject()
                    .put("name", call.name)
                    .put("ok", step.result.ok)
                    .put("result", step.result.message)
                    .toString()
            }
            turns += Turn.ToolResponses(results)
            if (!followUp || dryRun) {
                val reply = summarize(steps, parsed.text)
                turns += Turn.Assistant(reply)
                return result(reply, steps.all { it.result.ok })
            }
        }
        val reply = summarize(steps, "")
        turns += Turn.Assistant(reply)
        return result(reply, steps.all { it.result.ok })
    }

    private suspend fun execute(call: ToolCall, dryRun: Boolean, confirm: suspend (String) -> Boolean): AgentStep {
        val tool = registry.get(call.name)
            ?: return AgentStep(call, "неизвестный инструмент ${call.name}", ToolResult(false, "Такого действия я пока не умею"))
        val description = runCatching { tool.describe(call) }.getOrDefault(call.toString())
        when (gate.level(tool)) {
            PermissionLevel.DENY -> return AgentStep(
                call, description,
                ToolResult(false, "Запрещено в разрешениях: «${tool.category.title}»"),
            )
            PermissionLevel.ASK -> {
                if (dryRun) return AgentStep(call, description, ToolResult(true, "[проверка] спросил бы: $description"))
                if (!confirm(description.replaceFirstChar { it.uppercase() } + "?")) {
                    return AgentStep(call, description, ToolResult(false, "Отменено"))
                }
            }
            PermissionLevel.ALLOW -> Unit
        }
        if (dryRun) return AgentStep(call, description, ToolResult(true, "[проверка] $description"))
        val result = try {
            tool.execute(call)
        } catch (e: Exception) {
            ToolResult(false, "Ошибка: ${e.message ?: e.javaClass.simpleName}")
        }
        return AgentStep(call, description, result)
    }

    private fun summarize(steps: List<AgentStep>, text: String): String {
        val msgs = steps.map { it.result.message }.filter { it.isNotBlank() }.distinct()
        val head = text.trim()
        return when {
            msgs.isEmpty() -> head.ifBlank { "Готово" }
            head.isNotEmpty() -> head + "\n" + msgs.joinToString("\n")
            msgs.size == 1 -> msgs[0]
            else -> msgs.joinToString("\n")
        }
    }

    companion object {
        const val MAX_ROUNDS = 3
        const val MAX_CALLS = 4
        const val MAX_TOKENS = 640
    }
}
