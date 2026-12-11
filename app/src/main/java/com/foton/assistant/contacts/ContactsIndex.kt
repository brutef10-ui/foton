package com.foton.assistant.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.ContactsContract
import com.foton.assistant.actions.AppMatcher

data class Contact(val name: String, val phones: List<String>)

/** Контакты телефона для «напиши Маше»: имя → номера. Кэш на 5 минут, всё остаётся на планшете. */
class ContactsIndex(private val context: Context) {
    @Volatile private var cache: List<Contact> = emptyList()
    @Volatile private var loadedAt = 0L

    fun granted(): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun all(): List<Contact> {
        if (!granted()) return emptyList()
        val now = SystemClock.elapsedRealtime()
        if (cache.isNotEmpty() && now - loadedAt < 300_000) return cache
        val map = LinkedHashMap<String, MutableSet<String>>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0)?.trim().orEmpty()
                val phone = normalizePhone(c.getString(1).orEmpty()) ?: continue
                if (name.isNotEmpty()) map.getOrPut(name) { LinkedHashSet() }.add(phone)
            }
        }
        cache = map.map { (n, p) -> Contact(n, p.toList()) }
        loadedAt = now
        return cache
    }

    fun find(query: String): Contact? = match(query, all())

    companion object {
        /** Номер только цифрами в международном виде (8XXXXXXXXXX → 7XXXXXXXXXX). */
        fun normalizePhone(raw: String): String? {
            var d = raw.filter { it.isDigit() }
            if (d.length == 11 && d.startsWith("8")) d = "7" + d.substring(1)
            if (d.length == 10 && d.startsWith("9")) d = "7$d"
            return d.takeIf { it.length >= 7 }
        }

        /** Уменьшительные имена → полные (часто в контактах записано полное). */
        private val DIMINUTIVE = mapOf(
            "маша" to "мария", "саша" to "александр", "шура" to "александр", "женя" to "евгени", "дима" to "дмитрий",
            "миша" to "михаил", "коля" to "николай", "петя" to "петр", "ваня" to "иван", "леша" to "алексей",
            "алеша" to "алексей", "сережа" to "сергей", "серега" to "сергей", "аня" to "анна", "катя" to "екатерина",
            "лена" to "елена", "оля" to "ольга", "наташа" to "наталья", "таня" to "татьяна", "света" to "светлана",
            "юля" to "юлия", "вова" to "владимир", "володя" to "владимир", "слава" to "слав", "костя" to "константин",
            "паша" to "павел", "гриша" to "григорий", "настя" to "анастасия", "даша" to "дарья", "ира" to "ирина",
            "галя" to "галина", "люба" to "любовь", "вика" to "виктория", "ксюша" to "ксения", "андрюша" to "андрей",
            "толя" to "анатолий", "витя" to "виктор", "рома" to "роман", "тема" to "артем", "тёма" to "артем",
            "юра" to "юрий", "гена" to "геннадий", "боря" to "борис", "лиза" to "елизавета", "соня" to "софия",
            "полина" to "полина", "надя" to "надежда", "вера" to "вера", "мила" to "людмила", "люда" to "людмила",
        )

        private val ENDINGS = listOf("ой", "ей", "ом", "ем", "ам", "ям", "е", "и", "у", "ю", "а", "я", "ы")

        /** Основа слова без падежного окончания: «Маше» → «маш», «Сергею» → «серге». */
        fun stem(word: String): String {
            val w = AppMatcher.normalize(word)
            for (e in ENDINGS) if (w.length > e.length + 2 && w.endsWith(e)) return w.dropLast(e.length)
            return w
        }

        fun match(query: String, contacts: List<Contact>): Contact? {
            val q = AppMatcher.normalize(query).removePrefix("для ").trim()
            if (q.isEmpty() || contacts.isEmpty()) return null
            val qStem = stem(q)
            val full = DIMINUTIVE.entries.firstOrNull { (d, _) -> stem(d) == qStem || d == q }?.value
            var best: Contact? = null
            var bestScore = 0f
            for (c in contacts) {
                val n = AppMatcher.normalize(c.name)
                val words = n.split(' ')
                val score = when {
                    n == q -> 1f
                    words.any { it == q } -> 0.95f
                    words.any { stem(it) == qStem } -> 0.9f
                    full != null && words.any { it.startsWith(full) } -> 0.85f
                    n.startsWith(qStem) || words.any { it.startsWith(qStem) && qStem.length >= 3 } -> 0.8f
                    else -> AppMatcher.similarity(n, q) * 0.85f
                }
                if (score > bestScore || (score == bestScore && best != null && c.name.length < best.name.length)) {
                    best = c
                    bestScore = score
                }
            }
            return best?.takeIf { bestScore >= 0.7f }
        }
    }
}
