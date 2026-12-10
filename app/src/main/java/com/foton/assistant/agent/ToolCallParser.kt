package com.foton.assistant.agent

import org.json.JSONObject

/** Разбор ответа Qwen3: вызовы в <tool_call>{...}</tool_call> и обычный текст вокруг. */
object ToolCallParser {
    data class Parsed(val calls: List<ToolCall>, val text: String, val malformed: Int)

    private val think = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)

    fun parse(raw: String): Parsed {
        var s = raw.replace(think, "")
        // Незакрытый <think> (обрезан лимитом) — выбросить целиком.
        s.indexOf("<think>").takeIf { it >= 0 }?.let { s = s.substring(0, it) }

        val calls = ArrayList<ToolCall>()
        var malformed = 0
        val text = StringBuilder()
        var i = 0
        while (true) {
            val start = s.indexOf(OPEN, i)
            if (start < 0) {
                text.append(s.substring(i))
                break
            }
            text.append(s, i, start)
            val bodyStart = start + OPEN.length
            val end = s.indexOf(CLOSE, bodyStart)
            val body = if (end >= 0) s.substring(bodyStart, end) else s.substring(bodyStart)
            val call = parseCall(body)
            if (call != null) calls += call else malformed++
            if (end < 0) break
            i = end + CLOSE.length
        }
        var rest = text.toString().trim()
        // Иногда модель пишет JSON вызова без тегов.
        if (calls.isEmpty() && rest.startsWith("{") && rest.contains("\"name\"")) {
            parseCall(rest)?.let {
                calls += it
                rest = ""
            }
        }
        return Parsed(calls, rest, malformed)
    }

    private fun parseCall(body: String): ToolCall? {
        val a = body.indexOf('{')
        val b = body.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return try {
            val o = JSONObject(body.substring(a, b + 1))
            val name = o.optString("name", "").trim()
            if (name.isEmpty()) return null
            val args = when (val v = o.opt("arguments")) {
                is JSONObject -> v
                is String -> runCatching { JSONObject(v) }.getOrDefault(JSONObject())
                else -> JSONObject()
            }
            ToolCall(name, args)
        } catch (_: Exception) {
            null
        }
    }

    private const val OPEN = "<tool_call>"
    private const val CLOSE = "</tool_call>"
}
