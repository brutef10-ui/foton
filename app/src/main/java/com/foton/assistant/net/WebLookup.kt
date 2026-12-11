package com.foton.assistant.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Поиск информации для ответа модели: краткие статьи Википедии + выдача DuckDuckGo (без ключей и аккаунтов).
 * В сеть уходит только поисковый запрос, больше ничего.
 */
class WebLookup(private val timeoutMs: Int = 7000) {

    data class Hit(val title: String, val snippet: String, val url: String) {
        val domain: String get() = runCatching { URL(url).host.removePrefix("www.") }.getOrDefault("")
    }

    data class Article(val title: String, val text: String)

    data class Video(val id: String, val title: String, val views: String = "", val channel: String = "")

    data class Found(val articles: List<Article>, val hits: List<Hit>, val errors: List<String>) {
        val isEmpty: Boolean get() = articles.isEmpty() && hits.isEmpty()
    }

    suspend fun lookup(query: String): Found = coroutineScope {
        val cyr = query.any { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' || it == 'Ё' }
        val wiki = async { safe { wikipedia(query, if (cyr) "ru" else "en") } }
        val ddg = async { safe { duckDuckGo(query, if (cyr) "ru-ru" else "wt-wt") } }
        val w = wiki.await()
        val d = ddg.await()
        var articles = w.getOrNull().orEmpty()
        if (articles.isEmpty() && cyr) articles = safe { wikipedia(query, "en") }.getOrNull().orEmpty()
        Found(
            articles,
            d.getOrNull().orEmpty(),
            listOfNotNull(w.exceptionOrNull()?.let { "Википедия: ${it.message}" }, d.exceptionOrNull()?.let { "DuckDuckGo: ${it.message}" }),
        )
    }

    /** Выдача поиска (DuckDuckGo) — для исследований. */
    suspend fun search(query: String): List<Hit> {
        val cyr = query.any { it in 'а'..'я' || it in 'А'..'Я' }
        return safe { duckDuckGo(query, if (cyr) "ru-ru" else "wt-wt") }.getOrNull().orEmpty()
    }

    /** Основной текст страницы (без меню, скриптов и разметки), не длиннее [maxChars]. */
    suspend fun fetchPage(url: String, maxChars: Int = 4000): String? =
        safe { withContext(Dispatchers.IO) { extractText(request(url, null), maxChars) } }.getOrNull()?.takeIf { it.length > 200 }

    /** Видео по теме: названия, просмотры, каналы (сигнал спроса для исследований). */
    suspend fun youtubeSearch(query: String, limit: Int = 8): List<Video> =
        safe {
            withContext(Dispatchers.IO) {
                val q = URLEncoder.encode(query, "UTF-8")
                parseYouTubeList(request("https://www.youtube.com/results?search_query=$q&hl=ru", null, cookie = "CONSENT=YES+1"), limit)
            }
        }.getOrNull().orEmpty()

    /** Первое обычное видео по запросу: страница поиска YouTube, запасной путь — DuckDuckGo по youtube.com. */
    suspend fun firstYouTubeVideo(query: String): Video? {
        val fromYouTube = safe {
            withContext(Dispatchers.IO) {
                val q = URLEncoder.encode(query, "UTF-8")
                parseYouTubeResults(request("https://www.youtube.com/results?search_query=$q&hl=ru", null, cookie = "CONSENT=YES+1"))
            }
        }.getOrNull()
        if (fromYouTube != null) return fromYouTube
        val hits = safe { duckDuckGo("site:youtube.com $query", "wt-wt") }.getOrNull().orEmpty()
        for (h in hits) {
            val id = Regex("""[?&]v=([A-Za-z0-9_-]{11})""").find(h.url)?.groupValues?.get(1)
                ?: Regex("""youtu\.be/([A-Za-z0-9_-]{11})""").find(h.url)?.groupValues?.get(1)
                ?: continue
            return Video(id, h.title.removeSuffix(" - YouTube").trim())
        }
        return null
    }

    private suspend fun <T> safe(block: suspend () -> T): Result<T> =
        withTimeoutOrNull(timeoutMs + 2000L) { runCatching { block() } } ?: Result.failure(IllegalStateException("нет ответа"))

    private suspend fun wikipedia(query: String, lang: String): List<Article> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query, "UTF-8")
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&format=json&generator=search&gsrsearch=$q" +
            "&gsrlimit=2&prop=extracts&exintro=1&explaintext=1&exsentences=5&redirects=1"
        parseWikipedia(get(url))
    }

    private suspend fun duckDuckGo(query: String, region: String): List<Hit> = withContext(Dispatchers.IO) {
        val body = "q=" + URLEncoder.encode(query, "UTF-8") + "&kl=$region"
        val html = post("https://html.duckduckgo.com/html/", body)
        parseDuckDuckGo(html).ifEmpty { parseDuckDuckGoLite(html) }
    }

    private fun get(url: String): String = request(url, null)

    private fun post(url: String, form: String): String = request(url, form)

    private fun request(url: String, form: String?, cookie: String? = null): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", if (url.contains("wikipedia")) WIKI_AGENT else BROWSER_AGENT)
            c.setRequestProperty("Accept-Language", "ru,en;q=0.8")
            if (cookie != null) c.setRequestProperty("Cookie", cookie)
            if (form != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.outputStream.use { it.write(form.toByteArray()) }
            }
            val code = c.responseCode
            if (code !in 200..299) error("HTTP $code")
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (out.size() < MAX_BYTES) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            return out.toString("UTF-8")
        } finally {
            c.disconnect()
        }
    }

    companion object {
        private const val MAX_BYTES = 800 * 1024
        private const val BROWSER_AGENT =
            "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
        private const val WIKI_AGENT = "FotonAssistant/0.4 (Android; personal assistant)"

        /** Первый videoRenderer в ytInitialData (реклама и Shorts идут другими блоками). */
        fun parseYouTubeResults(html: String): Video? {
            val m = Regex(""""videoRenderer":\{"videoId":"([A-Za-z0-9_-]{11})"""").find(html) ?: return null
            val tail = html.substring(m.range.last, minOf(html.length, m.range.last + 4000))
            val title = Regex(""""title":\{"runs":\[\{"text":"((?:[^"\\]|\\.)*)"""").find(tail)?.groupValues?.get(1)
                ?.let { runCatching { org.json.JSONArray("[\"$it\"]").getString(0) }.getOrDefault(it) }
                .orEmpty()
            return Video(m.groupValues[1], title)
        }

        /** Список видео из ytInitialData: id, название, просмотры, канал. */
        fun parseYouTubeList(html: String, limit: Int): List<Video> {
            val out = ArrayList<Video>()
            val starts = Regex(""""videoRenderer":\{"videoId":"([A-Za-z0-9_-]{11})"""").findAll(html)
            for (m in starts) {
                val tail = html.substring(m.range.last, minOf(html.length, m.range.last + 6000))
                fun field(re: String) = Regex(re).find(tail)?.groupValues?.get(1)
                    ?.let { runCatching { org.json.JSONArray("[\"$it\"]").getString(0) }.getOrDefault(it) }.orEmpty()
                val title = field(""""title":\{"runs":\[\{"text":"((?:[^"\\]|\\.)*)"""")
                val views = field(""""viewCountText":\{"simpleText":"((?:[^"\\]|\\.)*)"""")
                val channel = field(""""ownerText":\{"runs":\[\{"text":"((?:[^"\\]|\\.)*)"""")
                if (out.none { it.id == m.groupValues[1] }) out += Video(m.groupValues[1], title, views, channel)
                if (out.size >= limit) break
            }
            return out
        }

        /** Читаемый текст страницы: абзацы длиннее 60 символов, без скриптов, стилей, меню. */
        fun extractText(html: String, maxChars: Int): String {
            var h = html
            for (tag in listOf("script", "style", "noscript", "svg", "nav", "header", "footer", "aside", "form")) {
                h = h.replace(Regex("<$tag\\b[^>]*>.*?</$tag>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
            }
            h = h.replace(Regex("<(br|/p|/div|/li|/h[1-6]|/tr)[^>]*>", RegexOption.IGNORE_CASE), "\n")
            val text = decodeEntities(h.replace(Regex("<[^>]+>"), " "))
            val sb = StringBuilder()
            for (line in text.lines()) {
                val l = line.replace(Regex("\\s+"), " ").trim()
                if (l.length < 60) continue
                if (sb.length + l.length > maxChars) break
                sb.append(l).append('\n')
            }
            return sb.toString().trim()
        }

        fun parseWikipedia(json: String): List<Article> {
            val pages = JSONObject(json).optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
            val list = ArrayList<Pair<Int, Article>>()
            for (key in pages.keys()) {
                val p = pages.getJSONObject(key)
                val text = p.optString("extract").trim()
                if (text.isNotEmpty()) list += p.optInt("index", 99) to Article(p.optString("title"), text)
            }
            return list.sortedBy { it.first }.map { it.second }
        }

        private val ddgLink = Regex("""<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        private val ddgSnippet = Regex("""class="result__snippet"[^>]*>(.*?)</(?:a|div|td)>""", RegexOption.DOT_MATCHES_ALL)
        private val liteLink = Regex("""<a[^>]*href="([^"]+)"[^>]*class=['"]result-link['"][^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        private val liteSnippet = Regex("""class=['"]result-snippet['"][^>]*>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL)

        fun parseDuckDuckGo(html: String): List<Hit> = pair(html, ddgLink, ddgSnippet)

        fun parseDuckDuckGoLite(html: String): List<Hit> = pair(html, liteLink, liteSnippet)

        private fun pair(html: String, link: Regex, snippet: Regex): List<Hit> {
            val links = link.findAll(html).toList()
            val snippets = snippet.findAll(html).map { clean(it.groupValues[1]) }.toList()
            val out = ArrayList<Hit>()
            for ((i, m) in links.withIndex()) {
                val url = realUrl(decodeEntities(m.groupValues[1]))
                if (url.contains("duckduckgo.com/y.js") || url.isEmpty()) continue // реклама
                val title = clean(m.groupValues[2])
                if (title.isEmpty()) continue
                out += Hit(title, snippets.getOrElse(i) { "" }, url)
                if (out.size >= 6) break
            }
            return out
        }

        /** Ссылки выдачи ведут через //duckduckgo.com/l/?uddg=<настоящий адрес>. */
        fun realUrl(href: String): String {
            val u = if (href.startsWith("//")) "https:$href" else href
            val m = Regex("[?&]uddg=([^&]+)").find(u) ?: return u
            return runCatching { URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrDefault(u)
        }

        fun clean(html: String): String =
            decodeEntities(html.replace(Regex("<[^>]+>"), "")).replace(Regex("\\s+"), " ").trim()

        fun decodeEntities(s: String): String {
            var t = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
            t = Regex("&#(\\d+);").replace(t) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
            t = Regex("&#x([0-9a-fA-F]+);").replace(t) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value }
            return t
        }

        /** Сжатая выжимка для модели: статьи + сниппеты, не длиннее [maxChars]. */
        fun compose(found: Found, maxChars: Int = 1200): String = buildString {
            for (a in found.articles.take(2)) {
                append("Википедия — ").append(a.title).append(": ").append(a.text.take(500)).append("\n\n")
            }
            if (found.hits.isNotEmpty()) {
                append("Результаты поиска:\n")
                found.hits.forEachIndexed { i, h ->
                    val line = "${i + 1}. ${h.title}${if (h.domain.isNotEmpty()) " (${h.domain})" else ""}: ${h.snippet}\n"
                    if (length + line.length > maxChars) return@forEachIndexed
                    append(line)
                }
            }
        }.trim().take(maxChars)
    }
}
