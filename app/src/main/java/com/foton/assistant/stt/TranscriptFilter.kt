package com.foton.assistant.stt

/**
 * Отсев типичных «галлюцинаций» Whisper на шуме и тишине
 * (особенно русских: «Субтитры сделал…», «Продолжение следует…»).
 */
object TranscriptFilter {
    private val annotations = Regex("""\[[^\]]*]|\([^)]*\)|\*[^*]*\*""")
    private val junk = listOf(
        "субтитр", "продолжение следует", "спасибо за просмотр", "редактор", "корректор",
        "dimatorzok", "подписывайтесь", "ставьте лайк", "до новых встреч", "amara.org",
    )

    fun clean(text: String, noSpeechProb: Float): String? {
        var t = text.replace(annotations, " ").replace(Regex("\\s+"), " ").trim()
        t = t.trim('-', '—', ' ')
        if (t.isEmpty()) return null
        if (t.none { it.isLetterOrDigit() }) return null
        val lower = t.lowercase()
        if (t.length < 80 && junk.any { lower.contains(it) }) return null
        if (noSpeechProb > 0.6f && t.length < 25) return null
        return t
    }
}
