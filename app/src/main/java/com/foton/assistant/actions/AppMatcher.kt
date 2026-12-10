package com.foton.assistant.actions

/** Приложение, которое можно открыть. */
data class AppEntry(val label: String, val packageName: String)

/**
 * Поиск приложения по названию, сказанному голосом: «ютуб» → YouTube, «телега» → Telegram,
 * «мои файлы» → Мои файлы. Учитывает транслитерацию, частые прозвища и опечатки распознавания.
 */
object AppMatcher {

    data class Match(val app: AppEntry, val score: Float)

    /** Разговорные названия → как приложение обычно подписано (латиницей или по-русски). */
    private val ALIASES: Map<String, List<String>> = mapOf(
        "ютуб" to listOf("youtube"), "ютьюб" to listOf("youtube"), "ютюб" to listOf("youtube"),
        "ютуб музыка" to listOf("youtube music"), "ютуб мьюзик" to listOf("youtube music"),
        "телега" to listOf("telegram"), "телеграм" to listOf("telegram"), "телеграмм" to listOf("telegram"),
        "ватсап" to listOf("whatsapp"), "вотсап" to listOf("whatsapp"), "вацап" to listOf("whatsapp"),
        "вк" to listOf("vk", "вконтакте"), "вконтакте" to listOf("vk", "вконтакте"),
        "хром" to listOf("chrome"), "гугл хром" to listOf("chrome"),
        "плей маркет" to listOf("play маркет", "google play", "play store"),
        "плеймаркет" to listOf("play маркет", "google play", "play store"),
        "гугл плей" to listOf("play маркет", "google play", "play store"),
        "галакси стор" to listOf("galaxy store"),
        "гугл карты" to listOf("карты", "maps"), "карты" to listOf("карты", "maps"),
        "заметки" to listOf("samsung notes", "заметки", "notes", "keep"),
        "файлы" to listOf("мои файлы", "my files", "files"),
        "проводник" to listOf("мои файлы", "my files", "files"),
        "браузер" to listOf("samsung internet", "интернет", "chrome"),
        "интернет" to listOf("samsung internet", "интернет"),
        "почта" to listOf("gmail", "почта", "email"), "джимейл" to listOf("gmail"),
        "гугл" to listOf("google"), "спотифай" to listOf("spotify"), "нетфликс" to listOf("netflix"),
        "тикток" to listOf("tiktok"), "тик ток" to listOf("tiktok"),
        "инстаграм" to listOf("instagram"), "инста" to listOf("instagram"),
        "дискорд" to listOf("discord"), "термукс" to listOf("termux"), "термакс" to listOf("termux"),
        "шизуку" to listOf("shizuku"), "клод" to listOf("claude"), "чат джипити" to listOf("chatgpt"),
        "джемини" to listOf("gemini"), "гемини" to listOf("gemini"), "яндекс" to listOf("яндекс", "yandex"),
        "сбер" to listOf("сбербанк", "сбер", "sber"), "сбербанк" to listOf("сбербанк", "sber"),
        "тинькофф" to listOf("т-банк", "тинькофф", "tinkoff"), "т банк" to listOf("т-банк", "t-bank"),
        "настройки" to listOf("настройки", "settings"), "камера" to listOf("камера", "camera"),
        "галерея" to listOf("галерея", "gallery"), "часы" to listOf("часы", "clock"),
        "будильник" to listOf("часы", "clock"), "таймер" to listOf("часы", "clock"),
        "калькулятор" to listOf("калькулятор", "calculator"), "календарь" to listOf("календарь", "calendar"),
        "контакты" to listOf("контакты", "contacts"), "сообщения" to listOf("сообщения", "messages"),
        "фото" to listOf("галерея", "google фото", "photos"),
    )

    private val TRANSLIT = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z",
        'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p",
        'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch",
        'ш' to "sh", 'щ' to "sch", 'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
    )

    fun normalize(s: String): String =
        s.lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    fun translit(s: String): String = buildString { for (c in s) append(TRANSLIT[c] ?: c.toString()) }

    /** Грубый «звуковой» ключ: латиница, без пробелов, похожие звуки склеены. */
    fun phonetic(s: String): String {
        var p = translit(normalize(s)).replace(" ", "")
            .replace("ph", "f").replace("w", "v").replace("th", "t").replace("ck", "k").replace("c", "k")
            .replace("kh", "h").replace("q", "k").replace("x", "ks")
            .replace("ou", "u").replace("yu", "u").replace("ju", "u")
            .replace("ee", "i").replace("oo", "u").replace("j", "dzh").replace(Regex("(.)\\1"), "$1")
        if (p.length > 3 && p.endsWith("e")) p = p.dropLast(1) // немая e: youtube, chrome
        return p
    }

    fun find(query: String, apps: List<AppEntry>): Match? = rank(query, apps).firstOrNull()?.takeIf { it.score >= 0.62f }

    fun rank(query: String, apps: List<AppEntry>): List<Match> {
        val q = normalize(query.removePrefix("приложение ").removePrefix("приложения "))
        if (q.isEmpty()) return emptyList()
        val variants = linkedSetOf(q)
        ALIASES[q]?.let { variants.addAll(it.map(::normalize)) }
        return apps.map { app ->
            var best = 0f
            for (v in variants) best = maxOf(best, score(v, app))
            Match(app, best)
        }.filter { it.score > 0f }
            .sortedWith(compareByDescending<Match> { it.score }.thenBy { it.app.label.length })
    }

    private fun score(q: String, app: AppEntry): Float {
        val label = normalize(app.label)
        if (label.isEmpty()) return 0f
        if (label == q) return 1f
        val qp = phonetic(q)
        val lp = phonetic(label)
        if (qp.isNotEmpty() && qp == lp) return 0.97f
        var s = 0f
        if (q.length >= 3 && (label.startsWith("$q ") || label.startsWith(q))) s = maxOf(s, 0.9f)
        if (q.length >= 3 && label.split(' ').any { it == q }) s = maxOf(s, 0.88f)
        if (q.length >= 4 && label.contains(q)) s = maxOf(s, 0.82f)
        if (qp.length >= 3 && lp.startsWith(qp)) s = maxOf(s, 0.86f)
        val pkg = app.packageName.lowercase()
        if (qp.length >= 4 && pkg.split('.').any { it == qp || it.startsWith(qp) }) s = maxOf(s, 0.8f)
        if (qp.length >= 3 && lp.isNotEmpty()) s = maxOf(s, similarity(qp, lp) * 0.92f)
        return s
    }

    /** 1 − расстояние Левенштейна / длина большей строки. */
    fun similarity(a: String, b: String): Float {
        if (a == b) return 1f
        val n = a.length
        val m = b.length
        if (n == 0 || m == 0) return 0f
        var prev = IntArray(m + 1) { it }
        var cur = IntArray(m + 1)
        for (i in 1..n) {
            cur[0] = i
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return 1f - prev[m].toFloat() / maxOf(n, m)
    }
}
