package com.foton.assistant.research

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

data class Research(
    val id: Long,
    val task: String,
    val status: Status,
    val progress: String,
    val report: String,
    val started: Long,
    val finished: Long = 0,
    val sources: Int = 0,
    /** Что с Claude: "" — не спрашивали, иначе итог («проверил отчёт» / причина ошибки). */
    val claude: String = "",
) {
    enum class Status(val title: String) { RUNNING("идёт"), DONE("готово"), FAILED("ошибка"), CANCELLED("остановлено") }
}

/** Исследования и отчёты: файл в папке приложения. */
class ResearchStore(context: Context) {
    private val file = File(File(context.filesDir, "research").apply { mkdirs() }, "index.json")
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "foton-research-store") }
    private val _items = MutableStateFlow(read())
    val items: StateFlow<List<Research>> = _items.asStateFlow()

    init {
        // Прерванные при перезапуске приложения.
        if (_items.value.any { it.status == Research.Status.RUNNING }) {
            _items.value = _items.value.map {
                if (it.status == Research.Status.RUNNING) it.copy(status = Research.Status.CANCELLED, progress = "прервано перезапуском") else it
            }
            persist()
        }
    }

    @Synchronized
    fun upsert(r: Research) {
        val list = _items.value.filterNot { it.id == r.id } + r
        _items.value = list.sortedByDescending { it.started }.take(50)
        persist()
    }

    fun get(id: Long): Research? = _items.value.firstOrNull { it.id == id }

    @Synchronized
    fun remove(id: Long) {
        _items.value = _items.value.filterNot { it.id == id }
        persist()
    }

    private fun persist() {
        val arr = JSONArray()
        for (r in _items.value) {
            arr.put(
                JSONObject().put("id", r.id).put("task", r.task).put("status", r.status.name).put("progress", r.progress)
                    .put("report", r.report).put("started", r.started).put("finished", r.finished).put("sources", r.sources)
                    .put("claude", r.claude),
            )
        }
        val text = arr.toString()
        io.execute {
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(text)
                tmp.renameTo(file)
            }
        }
    }

    private fun read(): List<Research> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Research(
                o.getLong("id"), o.getString("task"),
                runCatching { Research.Status.valueOf(o.getString("status")) }.getOrDefault(Research.Status.FAILED),
                o.optString("progress"), o.optString("report"), o.optLong("started"), o.optLong("finished"),
                o.optInt("sources"), o.optString("claude"),
            )
        }
    }.getOrDefault(emptyList())
}
