package com.foton.assistant.agent

/** Набор инструментов; порядок = порядок в промпте. Состав меняется по этапам. */
class ToolRegistry(val tools: List<Tool>) {
    private val byName = tools.associateBy { it.name }
    fun get(name: String): Tool? = byName[name]
}

/** Проверка разрешений кодом до выполнения. Экран категорий — этап 4; пока всё безопасное разрешено. */
object PermissionGate {
    sealed interface Decision {
        data object Allow : Decision
        data class Deny(val reason: String) : Decision
    }

    fun check(tool: Tool, @Suppress("UNUSED_PARAMETER") call: ToolCall): Decision =
        if (tool.category == null) Decision.Allow
        else Decision.Deny("Категория «${tool.category!!.title}» пока запрещена: экран разрешений появится на этапе 4")
}
