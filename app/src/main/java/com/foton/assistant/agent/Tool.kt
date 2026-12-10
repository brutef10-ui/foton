package com.foton.assistant.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * Категории действий для экрана разрешений (этап 4). Проверку делает код до выполнения,
 * а не модель. null — безопасное действие (открыть экран, приложение).
 */
enum class PermissionCategory(val title: String) {
    PAYMENTS("Оплата и покупки"),
    DELETE("Удаление файлов, приложений, данных"),
    MESSAGES("Сообщения, письма, звонки"),
    SYSTEM_SETTINGS("Изменение системных настроек"),
    INSTALL("Установка и удаление приложений"),
    RESET("Сброс и очистка устройства"),
    PERSONAL_DATA("Личные данные: контакты, фото, файлы"),
    CLAUDE("Передача задач в Claude Code"),
}

/** Параметр инструмента (подмножество JSON Schema, понятное модели). */
data class ToolParam(
    val name: String,
    val description: String,
    val type: String = "string",
    val enum: List<String>? = null,
    val required: Boolean = true,
)

data class ToolResult(
    val ok: Boolean,
    /** Что показать пользователю. */
    val message: String,
    /** Нужно ли вернуть результат модели для следующего шага (поиск, чтение экрана). */
    val needsFollowUp: Boolean = false,
)

data class ToolCall(val name: String, val arguments: JSONObject) {
    fun str(key: String): String = arguments.optString(key, "").trim()
    override fun toString(): String = "$name($arguments)"
}

interface Tool {
    val name: String
    val description: String
    val params: List<ToolParam>
    val category: PermissionCategory? get() = null

    /** Подпись для журнала/ленты без выполнения (проверка текстом). */
    fun describe(call: ToolCall): String = call.toString()

    suspend fun execute(call: ToolCall): ToolResult

    /** Описание в формате, на котором обучен Qwen3 (как в его chat template). */
    fun schemaJson(): JSONObject {
        val props = JSONObject()
        val required = JSONArray()
        for (p in params) {
            val o = JSONObject().put("type", p.type).put("description", p.description)
            p.enum?.let { o.put("enum", JSONArray(it)) }
            props.put(p.name, o)
            if (p.required) required.put(p.name)
        }
        val parameters = JSONObject().put("type", "object").put("properties", props).put("required", required)
        val fn = JSONObject().put("name", name).put("description", description).put("parameters", parameters)
        return JSONObject().put("type", "function").put("function", fn)
    }
}
