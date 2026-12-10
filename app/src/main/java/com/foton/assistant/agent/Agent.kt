package com.foton.assistant.agent

import com.foton.assistant.llm.LlmService
import com.foton.assistant.llm.QwenPrompt
import com.foton.llama.GenStats
import org.json.JSONObject

/** Одно действие команды: что вызвала модель и чем кончилось. */
data class AgentStep(val call: ToolCall, val description: String, val result: ToolResult)

data class AgentResult(
    /** Ответ пользователю (короткий текст у круга). */
    val reply: String,
    val ok: Boolean,
    val steps: List<AgentStep>,
    /** Сырые ответы модели по раундам (для экрана проверки). */
    val raw: List<String>,
    val stats: List<GenStats>,
) {
    val promptTokens: Int get() = stats.sumOf { it.promptTokens }
    val genTokens: Int get() = stats.sumOf { it.genTokens }
    val llmMs: Long get() = stats.sumOf { it.promptMs + it.genMs }.toLong()
}

/**
 * Команда → Qwen → вызовы инструментов → результат. Разрешения проверяет код (PermissionGate),
 * а не модель. Если инструменту нужен ответ для следующего шага — до [MAX_ROUNDS] раундов.
 */
class Agent(private val llm: LlmService, val registry: ToolRegistry) {

    val systemPrefix: String by lazy { QwenPrompt.systemPrefix(registry.tools) }

    suspend fun run(command: String, dryRun: Boolean = false): AgentResult {
        val turns = mutableListOf<QwenPrompt.Turn>(QwenPrompt.Turn.User(command.trim()))
        val steps = ArrayList<AgentStep>()
        val raw = ArrayList<String>()
        val stats = ArrayList<GenStats>()

        repeat(MAX_ROUNDS) { round ->
            val gen = llm.generate(QwenPrompt.suffix(turns), MAX_TOKENS, QwenPrompt.STOPS)
            raw += gen.text
            stats += gen.stats
            val parsed = ToolCallParser.parse(gen.text)

            if (parsed.calls.isEmpty()) {
                val text = parsed.text.ifBlank {
                    if (parsed.malformed > 0) "Не разобрал ответ модели" else "Не понял команду"
                }
                val ok = parsed.malformed == 0 && parsed.text.isNotBlank()
                return AgentResult(if (round == 0) text else summarize(steps, text), ok || steps.any { it.result.ok }, steps, raw, stats)
            }

            val results = ArrayList<String>()
            var followUp = false
            for (call in parsed.calls.take(MAX_CALLS)) {
                val step = execute(call, dryRun)
                steps += step
                followUp = followUp || step.result.needsFollowUp
                results += JSONObject()
                    .put("name", call.name)
                    .put("ok", step.result.ok)
                    .put("result", step.result.message)
                    .toString()
            }
            if (!followUp || dryRun) {
                return AgentResult(summarize(steps, parsed.text), steps.all { it.result.ok }, steps, raw, stats)
            }
            turns += QwenPrompt.Turn.Assistant(gen.text)
            turns += QwenPrompt.Turn.ToolResponses(results)
        }
        return AgentResult(summarize(steps, ""), steps.all { it.result.ok }, steps, raw, stats)
    }

    private suspend fun execute(call: ToolCall, dryRun: Boolean): AgentStep {
        val tool = registry.get(call.name)
            ?: return AgentStep(call, "неизвестный инструмент ${call.name}", ToolResult(false, "Такого действия я пока не умею"))
        val description = runCatching { tool.describe(call) }.getOrDefault(call.toString())
        when (val d = PermissionGate.check(tool, call)) {
            is PermissionGate.Decision.Deny -> return AgentStep(call, description, ToolResult(false, d.reason))
            PermissionGate.Decision.Allow -> Unit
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
        return when {
            msgs.isEmpty() -> text.ifBlank { "Готово" }
            msgs.size == 1 -> msgs[0]
            else -> msgs.joinToString("\n")
        }
    }

    companion object {
        const val MAX_ROUNDS = 3
        const val MAX_CALLS = 4
        const val MAX_TOKENS = 192
    }
}
