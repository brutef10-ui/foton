package com.foton.assistant.agent

import com.foton.assistant.core.Settings

/** Набор инструментов; порядок = порядок в промпте. */
class ToolRegistry(val tools: List<Tool>) {
    private val byName = tools.associateBy { it.name }
    fun get(name: String): Tool? = byName[name]
}

/** Проверка разрешений кодом до выполнения: уровень берётся с экрана «Разрешения». */
class PermissionGate(private val settings: Settings) {
    fun level(tool: Tool): PermissionLevel = settings.current.permission(tool.category)
}
