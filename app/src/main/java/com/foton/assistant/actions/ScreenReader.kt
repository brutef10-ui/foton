package com.foton.assistant.actions

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Текст того, что сейчас на экране: окна приложений (без окон Фотона), подписи, кнопки, поля.
 * Читается через службу спец. возможностей, остаётся на планшете.
 */
object ScreenReader {

    fun read(service: AccessibilityService, maxChars: Int = 3500): String? {
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        val apps = windows.filter {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() != service.packageName
        }.take(2)
        if (apps.isEmpty()) {
            val root = service.rootInActiveWindow ?: return null
            if (root.packageName?.toString() == service.packageName) return null
            return buildString { describe(service, root, null, this, maxChars) }.trim().ifEmpty { null }
        }
        val sb = StringBuilder()
        for (w in apps) {
            val root = w.root ?: continue
            describe(service, root, w.title?.toString(), sb, maxChars)
            if (sb.length >= maxChars) break
            sb.append('\n')
        }
        return sb.toString().trim().ifEmpty { null }
    }

    private fun describe(service: AccessibilityService, root: AccessibilityNodeInfo, title: String?, sb: StringBuilder, maxChars: Int) {
        val pkg = root.packageName?.toString().orEmpty()
        val label = runCatching {
            val pm = service.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
        sb.append("Приложение: ").append(label)
        if (!title.isNullOrBlank() && title != label) sb.append(" — ").append(title)
        sb.append('\n')

        val recent = ArrayDeque<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < MAX_NODES && sb.length < maxChars) {
            val node = stack.removeLast()
            visited++
            if (!node.isVisibleToUser) continue
            line(node)?.let { text ->
                if (text !in recent) {
                    sb.append(text.take(400)).append('\n')
                    recent.addLast(text)
                    if (recent.size > 4) recent.removeFirst()
                }
            }
            for (i in node.childCount - 1 downTo 0) node.getChild(i)?.let { stack.addLast(it) }
        }
        if (sb.length > maxChars) sb.setLength(maxChars)
    }

    @Suppress("DEPRECATION")
    private fun line(n: AccessibilityNodeInfo): String? {
        val cls = n.className?.toString().orEmpty()
        val text = n.text?.toString()?.trim().orEmpty()
        val desc = n.contentDescription?.toString()?.trim().orEmpty()
        val main = text.ifEmpty { desc }
        return when {
            n.isEditable -> "[поле ввода] " + main.ifEmpty { n.hintText?.toString().orEmpty() }
            n.isCheckable && main.isNotEmpty() -> (if (n.isChecked) "[вкл] " else "[выкл] ") + main
            cls.endsWith("Button") && main.isNotEmpty() -> "[кнопка] $main"
            main.isEmpty() -> null
            cls.endsWith("ImageView") || cls.endsWith("Image") -> "[картинка] $main"
            n.isClickable && text.isEmpty() -> "[кнопка] $main"
            else -> main
        }?.replace(Regex("\\s+"), " ")?.trim()?.ifEmpty { null }
    }

    private const val MAX_NODES = 900
}
