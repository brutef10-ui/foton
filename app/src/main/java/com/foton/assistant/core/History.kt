package com.foton.assistant.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class HistoryEntry(
    val time: Long,
    /** Что сказал пользователь (распознанный текст). */
    val heard: String,
    /** Что ответил Фотон. */
    val reply: String,
    /** Тайминги и вызовы инструментов — мелким шрифтом. */
    val details: String = "",
    val ok: Boolean = true,
)

/** Лента команд текущего запуска (в БД переедет на этапе 4–6). */
class History {
    private val _items = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val items: StateFlow<List<HistoryEntry>> = _items.asStateFlow()

    fun add(entry: HistoryEntry) {
        _items.value = (listOf(entry) + _items.value).take(100)
    }

    fun clear() {
        _items.value = emptyList()
    }
}
