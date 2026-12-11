package com.foton.assistant.memory

import android.content.Context
import com.foton.assistant.actions.AppMatcher
import com.foton.assistant.llm.QwenPrompt.Turn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Факт о пользователе. */
data class Fact(val id: Long, val text: String, val time: Long, val source: Source) {
    enum class Source(val title: String) { AUTO("из разговора"), TOOL("попросил запомнить"), MANUAL("добавлен вручную") }
}

/** Одна команда и всё, что за ней последовало (вызовы, результаты, ответ). */
data class Exchange(val turns: List<Turn>, val reply: String, val time: Long) {
    val userText: String get() = (turns.firstOrNull() as? Turn.User)?.text.orEmpty()
}

/**
 * Память Фотона на диске: факты о пользователе и текущий разговор. Всё лежит в папке приложения,
 * никуда не отправляется. Запись — в отдельном потоке.
 */
class MemoryStore(context: Context) {
    private val dir = File(context.filesDir, "memory").apply { mkdirs() }
    private val factsFile = File(dir, "facts.json")
    private val dialogFile = File(dir, "dialog.json")
    private val metaFile = File(dir, "meta.json")
    private val styleFile = File(dir, "style.json")
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "foton-memory") }

    private val _facts = MutableStateFlow(readFacts())
    val facts: StateFlow<List<Fact>> = _facts.asStateFlow()

    private val _dialog = MutableStateFlow(readDialog())
    val dialog: StateFlow<List<Exchange>> = _dialog.asStateFlow()

    /** Примеры сообщений пользователя из переписок — по ним Фотон пишет «как он». */
    private val _style = MutableStateFlow(readStyle())
    val style: StateFlow<List<String>> = _style.asStateFlow()

    @Synchronized
    fun addStyleSamples(samples: List<String>) {
        val fresh = samples.map { it.trim() }.filter { it.length in 2..300 }.filterNot { it in _style.value }
        if (fresh.isEmpty()) return
        _style.value = (_style.value + fresh).takeLast(MAX_STYLE)
        save(styleFile, JSONArray(_style.value).toString())
    }

    @Synchronized
    fun clearStyle() {
        _style.value = emptyList()
        save(styleFile, "[]")
    }

    private fun readStyle(): List<String> = runCatching {
        val arr = JSONArray(styleFile.readText())
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())

    /** Время последнего разговора, уже разобранного на факты. */
    @Volatile var extractedUntil: Long = readMeta().optLong("extractedUntil", 0L)
        set(value) {
            field = value
            save(metaFile, JSONObject().put("extractedUntil", value).toString())
        }

    // ---------- Факты ----------

    /** @return false — такой (или почти такой) факт уже есть. */
    @Synchronized
    fun addFact(text: String, source: Fact.Source): Boolean {
        val t = text.trim().trimEnd('.').trim()
        if (t.length < 3) return false
        if (isDuplicate(t, _facts.value.map { it.text })) return false
        var list = _facts.value + Fact(System.currentTimeMillis(), t, System.currentTimeMillis(), source)
        // Не больше MAX_FACTS: первыми уходят старые автоматические.
        while (list.size > MAX_FACTS) {
            val victim = list.firstOrNull { it.source == Fact.Source.AUTO } ?: list.first()
            list = list - victim
        }
        _facts.value = list
        persistFacts()
        return true
    }

    @Synchronized
    fun removeFact(id: Long) {
        _facts.value = _facts.value.filterNot { it.id == id }
        persistFacts()
    }

    @Synchronized
    fun clearFacts() {
        _facts.value = emptyList()
        persistFacts()
    }

    // ---------- Разговор ----------

    @Synchronized
    fun append(exchange: Exchange) {
        _dialog.value = (_dialog.value + exchange).takeLast(MAX_EXCHANGES)
        persistDialog()
    }

    /** Забыть самые старые [count] обменов (не влезли в контекст модели). */
    @Synchronized
    fun dropOldest(count: Int) {
        if (count <= 0) return
        _dialog.value = _dialog.value.drop(count)
        persistDialog()
    }

    @Synchronized
    fun clearDialog() {
        _dialog.value = emptyList()
        persistDialog()
    }

    /** Разговор для новой команды: после долгого перерыва начинается заново. */
    fun dialogFor(now: Long): List<Exchange> {
        val d = _dialog.value
        val last = d.lastOrNull() ?: return emptyList()
        if (now - last.time > DIALOG_TTL_MS) {
            clearDialog()
            return emptyList()
        }
        return d
    }

    // ---------- Диск ----------

    private fun persistFacts() {
        val arr = JSONArray()
        for (f in _facts.value) {
            arr.put(JSONObject().put("id", f.id).put("text", f.text).put("time", f.time).put("source", f.source.name))
        }
        save(factsFile, arr.toString())
    }

    private fun persistDialog() {
        val arr = JSONArray()
        for (e in _dialog.value) arr.put(encode(e))
        save(dialogFile, arr.toString())
    }

    private fun save(file: File, text: String) {
        io.execute {
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(text)
                tmp.renameTo(file)
            }
        }
    }

    private fun readFacts(): List<Fact> = runCatching {
        val arr = JSONArray(factsFile.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Fact(
                o.getLong("id"), o.getString("text"), o.optLong("time"),
                runCatching { Fact.Source.valueOf(o.optString("source")) }.getOrDefault(Fact.Source.AUTO),
            )
        }
    }.getOrDefault(emptyList())

    private fun readDialog(): List<Exchange> = runCatching {
        val arr = JSONArray(dialogFile.readText())
        (0 until arr.length()).mapNotNull { decode(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun readMeta(): JSONObject = runCatching { JSONObject(metaFile.readText()) }.getOrDefault(JSONObject())

    companion object {
        const val MAX_FACTS = 60
        const val MAX_STYLE = 80
        const val MAX_EXCHANGES = 24
        /** Разговор старше 3 часов начинается заново. */
        const val DIALOG_TTL_MS = 3 * 60 * 60 * 1000L

        fun isDuplicate(text: String, existing: List<String>): Boolean {
            val n = AppMatcher.normalize(text)
            return existing.any {
                val m = AppMatcher.normalize(it)
                m == n || AppMatcher.similarity(m, n) >= 0.8f || (n.length > 12 && (m.contains(n) || n.contains(m)))
            }
        }

        fun encode(e: Exchange): JSONObject {
            val turns = JSONArray()
            for (t in e.turns) {
                turns.put(
                    when (t) {
                        is Turn.User -> JSONObject().put("u", t.text)
                        is Turn.Assistant -> JSONObject().put("a", t.raw)
                        is Turn.ToolResponses -> JSONObject().put("r", JSONArray(t.results))
                    },
                )
            }
            return JSONObject().put("turns", turns).put("reply", e.reply).put("time", e.time)
        }

        fun decode(o: JSONObject): Exchange? = runCatching {
            val arr = o.getJSONArray("turns")
            val turns = (0 until arr.length()).map { i ->
                val t = arr.getJSONObject(i)
                when {
                    t.has("u") -> Turn.User(t.getString("u"))
                    t.has("a") -> Turn.Assistant(t.getString("a"))
                    else -> {
                        val r = t.getJSONArray("r")
                        Turn.ToolResponses((0 until r.length()).map { r.getString(it) })
                    }
                }
            }
            Exchange(turns, o.optString("reply"), o.optLong("time"))
        }.getOrNull()
    }
}
