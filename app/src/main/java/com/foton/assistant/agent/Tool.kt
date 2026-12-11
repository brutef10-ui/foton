package com.foton.assistant.agent

import org.json.JSONArray
import org.json.JSONObject

/** Что Фотон делает с действием этой категории. Проверяет код до выполнения, а не модель. */
enum class PermissionLevel(val title: String) {
    ALLOW("Разрешено"),
    ASK("Спрашивать"),
    DENY("Запрещено"),
}

/**
 * Категории действий для экрана разрешений. [available] = false — действий этого типа пока нет
 * (появятся на следующих этапах), но уровень можно выставить заранее.
 */
enum class PermissionCategory(val title: String, val hint: String, val default: PermissionLevel, val available: Boolean) {
    OPEN_APPS("Открывать приложения", "«открой ютуб», «запусти камеру»", PermissionLevel.ALLOW, true),
    OPEN_SETTINGS("Открывать экраны настроек", "только открыть экран, без изменений", PermissionLevel.ALLOW, true),
    SEARCH("Открывать поиск", "YouTube, браузер, Play Маркет, карты", PermissionLevel.ALLOW, true),
    INTERNET("Искать информацию в интернете", "в сеть уходит только поисковый запрос (Википедия, DuckDuckGo)", PermissionLevel.ALLOW, true),
    SCREEN("Читать экран", "текст открытого приложения; остаётся на планшете", PermissionLevel.ALLOW, true),
    MEMORY("Запоминать факты обо мне", "интересы, стиль общения, просьбы «запомни»", PermissionLevel.ALLOW, true),
    SYSTEM_SETTINGS("Менять системные настройки", "Wi‑Fi, яркость, звук и т. п.", PermissionLevel.ASK, false),
    MESSAGES("Отправлять сообщения", "WhatsApp, Telegram, Viber, SMS — от твоего имени", PermissionLevel.ASK, true),
    PERSONAL_DATA("Личные данные", "контакты, фото, файлы", PermissionLevel.ASK, false),
    INSTALL("Установка и удаление приложений", "", PermissionLevel.ASK, false),
    DELETE("Удаление файлов и данных", "", PermissionLevel.ASK, false),
    PAYMENTS("Оплата и покупки", "", PermissionLevel.DENY, false),
    RESET("Сброс и очистка устройства", "", PermissionLevel.DENY, false),
    CLAUDE("Советоваться с Claude", "задача и собранные данные уходят в Claude Code (Termux)", PermissionLevel.ASK, true),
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
    /** Что передать модели вместо [message] (найденный текст, содержимое экрана). */
    val forModel: String? = null,
    /** Откуда взяты сведения (домены) — показываются под ответом. */
    val sources: List<String> = emptyList(),
)

data class ToolCall(val name: String, val arguments: JSONObject) {
    fun str(key: String): String = arguments.optString(key, "").trim()
    override fun toString(): String = "$name($arguments)"
}

interface Tool {
    val name: String
    val description: String
    val params: List<ToolParam>
    val category: PermissionCategory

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
