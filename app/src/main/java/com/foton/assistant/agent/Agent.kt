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
    val thought: Boolean = false,
) {
    val promptTokens: Int get() = stats.sumOf { it.promptTokens }
    val genTokens: Int get() = stats.sumOf { it.genTokens }
    val llmMs: Long get() = stats.sumOf { it.promptMs + it.genMs }.toLong()
    val drafted: Int get() = stats.sumOf { it.drafted }
    val accepted: Int get() = stats.sumOf { it.accepted }
}

/**
 * Команда → Qwen (с историей разговора) → вызовы инструментов → результат.
 * Разрешения проверяет код (PermissionGate): «Спрашивать» — подтверждение у пользователя,
 * «Запрещено» — отказ без выполнения. Инструменты с результатом для модели (интернет, экран) —
 * ещё раунд, в котором модель отвечает по полученным данным.
 */
class Agent(private val llm: LlmService, val registry: ToolRegistry, private val gate: PermissionGate) {

    val systemPrefix: String by lazy { QwenPrompt.systemPrefix(registry.tools) }

    suspend fun run(
        command: String,
        history: List<Exchange> = emptyList(),
        dryRun: Boolean = false,
        think: Boolean = false,
        confirm: suspend (String) -> Boolean = { true },
        onPartial: ((String) -> Unit)? = null,
        onStatus: ((String) -> Unit)? = null,
    ): AgentResult {
        var past = history
        var dropped = 0
        val turns = mutableListOf<Turn>(Turn.User(command.trim()))
        val steps = ArrayList<AgentStep>()
        val raw = ArrayList<String>()
        val stats = ArrayList<GenStats>()

        fun result(reply: String, ok: Boolean): AgentResult {
            val sources = steps.filter { it.result.ok }.flatMap { it.result.sources }.distinct()
            val shown = if (sources.isNotEmpty() && reply.isNotBlank()) "$reply\n\nИсточники: ${sources.joinToString(", ")}" else reply
            return AgentResult(shown, ok, steps, raw, stats, Exchange(turns.toList(), reply, System.currentTimeMillis()), dropped, think)
        }

        for (round in 0 until MAX_ROUNDS) {
            val thinking = think && round == 0
            // Разговор должен влезть в контекст вместе с ответом: старое отбрасываем половинами,
            // чтобы обрезка случалась редко (после неё кэш разговора считается заново).
            val budget = (if (thinking) THINK_BUDGET else 0) + MAX_TOKENS + 64
            var suffix = render(past, turns, thinking)
            while (past.isNotEmpty() && llm.prefixTokens + llm.tokenCount(suffix) + budget > llm.nCtx) {
                val cut = (past.size + 1) / 2
                past = past.drop(cut)
                dropped += cut
                suffix = render(past, turns, thinking)
            }

            val answer = if (thinking) {
                onStatus?.invoke("Размышляю…")
                generateThinking(suffix, raw, stats, onPartial)
            } else {
                val gen = llm.generate(suffix, MAX_TOKENS, QwenPrompt.STOPS, listener(onPartial))
                raw += gen.text
                stats += gen.stats
                gen.text
            }
            val parsed = ToolCallParser.parse(answer)
            turns += Turn.Assistant(answer)

            var calls = parsed.calls
            if (calls.isEmpty() && round == 0) {
                // Страховки: отказ на «найди …» → поиск; «не знаю» → сведения из интернета.
                val refused = SearchFallback.looksLikeRefusal(parsed.text)
                val fallback = (if (refused) SearchFallback.detect(command) else null)
                    ?: if ((refused || Fallbacks.looksUnsure(parsed.text)) && Fallbacks.isQuestion(command) &&
                        registry.get("web_lookup") != null
                    ) {
                        ToolCall("web_lookup", JSONObject().put("query", Fallbacks.queryOf(command)))
                    } else {
                        null
                    }
                if (fallback != null) {
                    // В истории разговора отказ заменяется вызовом — модель не «учится» отказывать.
                    turns[turns.lastIndex] = Turn.Assistant(
                        "<tool_call>\n" + JSONObject().put("name", fallback.name).put("arguments", fallback.arguments) + "\n</tool_call>",
                    )
                    calls = listOf(fallback)
                }
            }

            if (calls.isEmpty()) {
                val text = parsed.text.ifBlank {
                    if (parsed.malformed > 0) "Не разобрал ответ модели" else "Не понял команду"
                }
                val ok = parsed.malformed == 0 && parsed.text.isNotBlank()
                return result(summarize(steps, text), ok || steps.any { it.result.ok })
            }

            val results = ArrayList<String>()
            var followUp = false
            for (call in calls.take(MAX_CALLS)) {
                val tool = registry.get(call.name)
                if (tool != null) onStatus?.invoke(tool.describe(call).replaceFirstChar { it.uppercase() } + "…")
                val step = execute(call, dryRun, confirm)
                steps += step
                followUp = followUp || step.result.needsFollowUp
                results += JSONObject()
                    .put("name", call.name)
                    .put("ok", step.result.ok)
                    .put("result", step.result.forModel ?: step.result.message)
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
        return result(reply, steps.any { it.result.ok })
    }

    private fun render(past: List<Exchange>, turns: List<Turn>, thinking: Boolean): String {
        val all = past.flatMap { it.turns } + turns
        return if (thinking) QwenPrompt.suffixThinking(all) else QwenPrompt.suffix(all)
    }

    /**
     * Ответ с размышлением: модель рассуждает в <think> (не больше [THINK_BUDGET] токенов), потом отвечает.
     * Не уложилась — рассуждение закрывается принудительно, и она отвечает по тому, что успела.
     * Возвращает только ответ (без рассуждения).
     */
    private suspend fun generateThinking(
        suffix: String,
        raw: MutableList<String>,
        stats: MutableList<GenStats>,
        onPartial: ((String) -> Unit)?,
    ): String {
        val afterThink = onPartial?.let { cb ->
            TextListener { text ->
                val answer = text.substringAfter("</think>", "")
                val visible = answer.substringBefore("<tool_call>").trim()
                if (visible.isNotEmpty() && !visible.startsWith("<")) cb(visible)
            }
        }
        val first = llm.generate(suffix, THINK_BUDGET + MAX_TOKENS, QwenPrompt.STOPS, afterThink)
        raw += first.text
        stats += first.stats
        if (first.text.contains("</think>")) return first.text.substringAfter("</think>").trim()
        val closed = suffix + first.text.trimEnd() + "\n</think>\n\n"
        val second = llm.generate(closed, MAX_TOKENS, QwenPrompt.STOPS, listener(onPartial))
        raw += second.text
        stats += second.stats
        return second.text.trim()
    }

    private fun listener(onPartial: ((String) -> Unit)?): TextListener? = onPartial?.let { cb ->
        TextListener { text ->
            val visible = text.substringBefore("<tool_call>").trim()
            if (visible.isNotEmpty() && !visible.startsWith("<")) cb(visible)
        }
    }

    private suspend fun execute(call: ToolCall, dryRun: Boolean, confirm: suspend (String) -> Boolean): AgentStep {
        val tool = registry.get(call.name)
            ?: return AgentStep(call, "неизвестный инструмент ${call.name}", ToolResult(false, "Такого действия я пока не умею"))
        val description = runCatching { tool.describe(call) }.getOrDefault(call.toString())
        when (gate.level(tool)) {
            PermissionLevel.DENY -> return AgentStep(
                call, description,
                ToolResult(false, "Запрещено в разрешениях: «${tool.category.title}»", forModel = "Действие запрещено пользователем в разрешениях. Скажи об этом коротко."),
            )
            PermissionLevel.ASK -> {
                if (dryRun) return AgentStep(call, description, ToolResult(true, "[проверка] спросил бы: $description"))
                if (!confirm(description.replaceFirstChar { it.uppercase() } + "?")) {
                    return AgentStep(call, description, ToolResult(false, "Отменено", forModel = "Пользователь отказался. Не повторяй."))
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

    /** Ответ: текст модели + сообщения действий (кроме тех, чей результат модель уже пересказала). */
    private fun summarize(steps: List<AgentStep>, text: String): String {
        val msgs = steps.filterNot { it.result.needsFollowUp && it.result.ok }
            .map { it.result.message }.filter { it.isNotBlank() }.distinct()
        val head = text.trim()
        return when {
            msgs.isEmpty() -> head.ifBlank { "Готово" }
            head.isNotEmpty() -> head + "\n" + msgs.joinToString("\n")
            else -> msgs.joinToString("\n")
        }
    }

    companion object {
        const val MAX_ROUNDS = 3
        const val MAX_CALLS = 4
        const val MAX_TOKENS = 640
        const val THINK_BUDGET = 1024
    }
}
