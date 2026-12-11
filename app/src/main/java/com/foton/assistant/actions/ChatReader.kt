package com.foton.assistant.actions

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/**
 * Переписка в открытом чате любого мессенджера: свои сообщения стоят справа, чужие — слева.
 * Листает вверх, чтобы прочитать больше, и возвращается вниз.
 */
object ChatReader {

    data class Message(val mine: Boolean, val text: String)

    data class Chat(val app: String, val title: String, val messages: List<Message>) {
        fun render(): String = buildString {
            append("Чат: ").append(title.ifEmpty { "без названия" }).append(" (").append(app).append(")\n")
            for (m in messages) append(if (m.mine) "Я: " else "Собеседник: ").append(m.text).append('\n')
        }.trim()
    }

    /** Прямоугольник на экране (свой, чтобы разбор проверялся тестами без Android). */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2

        companion object {
            fun of(r: Rect) = Box(r.left, r.top, r.right, r.bottom)
        }
    }

    /** Текстовый узел с положением на экране. */
    data class Piece(val text: String, val bounds: Box, val editable: Boolean = false)

    private val noise = Regex("""^(\d{1,2}:\d{2}(\s?(AM|PM|ДП|ПП))?|[✓✔]+|сегодня|вчера|today|yesterday|\d+|печатает…?|typing…?|в сети|online)$""", RegexOption.IGNORE_CASE)

    /** Разобрать экран: заголовок — крупный текст сверху, сообщения — по сторонам. */
    fun parse(pieces: List<Piece>, screen: Box): Pair<String, List<Message>> {
        val top = screen.top + screen.height * 0.11f
        val title = pieces.filter { !it.editable && it.bounds.centerY < top && it.text.length in 2..60 && !noise.matches(it.text.trim()) }
            .minByOrNull { it.bounds.top }?.text.orEmpty()
        val input = pieces.filter { it.editable }.maxOfOrNull { it.bounds.top } ?: screen.bottom
        val out = ArrayList<Message>()
        for (p in pieces.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))) {
            if (p.editable || p.bounds.centerY < top || p.bounds.top >= input) continue
            val t = p.text.trim()
            if (t.isEmpty() || noise.matches(t)) continue
            val w = screen.width.toFloat()
            val left = (p.bounds.left - screen.left) / w
            val right = (screen.right - p.bounds.right) / w
            val mine = when {
                right < 0.08f && left > 0.2f -> true
                left < 0.12f && right > 0.2f -> false
                p.bounds.centerX > screen.centerX + w * 0.08f -> true
                p.bounds.centerX < screen.centerX - w * 0.08f -> false
                else -> continue // по центру — даты и служебные строки
            }
            if (out.lastOrNull()?.text == t) continue
            out += Message(mine, t)
        }
        return title to out
    }

    suspend fun read(service: AccessibilityService, scrollsUp: Int = 2): Chat? {
        val root = UiDriver.appRoot(service) ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        val app = runCatching {
            val pm = service.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
        var (title, messages) = snapshot(root)
        // Листаем вверх: более ранние сообщения добавляются в начало.
        val list = UiDriver.nodes(root).firstOrNull { it.isScrollable && it.className?.toString()?.contains("Recycler|ListView".toRegex()) == true }
            ?: UiDriver.nodes(root).filter { it.isScrollable }.maxByOrNull { UiDriver.bounds(it).height() }
        var scrolled = 0
        if (list != null) {
            repeat(scrollsUp) {
                if (!list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) return@repeat
                scrolled++
                delay(650)
                val r = UiDriver.appRoot(service, pkg) ?: return@repeat
                val (_, earlier) = snapshot(r)
                messages = merge(earlier, messages)
            }
            repeat(scrolled) {
                list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                delay(250)
            }
        }
        if (messages.isEmpty() && title.isEmpty()) return null
        return Chat(app, title, messages.takeLast(60))
    }

    private fun snapshot(root: AccessibilityNodeInfo): Pair<String, List<Message>> {
        val screen = Box.of(UiDriver.bounds(root))
        val pieces = UiDriver.nodes(root).mapNotNull { n ->
            val text = n.text?.toString() ?: return@mapNotNull null
            Piece(text, Box.of(UiDriver.bounds(n)), n.isEditable)
        }
        return parse(pieces, screen)
    }

    /** Склеить «раньше» и «сейчас» по общему участку, без повторов. */
    fun merge(earlier: List<Message>, current: List<Message>): List<Message> {
        if (earlier.isEmpty()) return current
        if (current.isEmpty()) return earlier
        for (k in minOf(earlier.size, current.size) downTo 1) {
            if (earlier.takeLast(k) == current.take(k)) return earlier + current.drop(k)
        }
        return earlier + current
    }
}
