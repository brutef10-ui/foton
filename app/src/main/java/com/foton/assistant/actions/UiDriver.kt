package com.foton.assistant.actions

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.delay

/** Действия в чужих приложениях через службу спец. возможностей: найти окно, поле, кнопку, вписать текст, нажать. */
object UiDriver {

    /** Корень верхнего окна приложения [pkg] (null — не открылось за [timeoutMs]). */
    suspend fun waitForApp(service: AccessibilityService, pkg: String?, timeoutMs: Long = 8000): AccessibilityNodeInfo? {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            appRoot(service, pkg)?.let { return it }
            delay(250)
        }
        return null
    }

    fun appRoot(service: AccessibilityService, pkg: String? = null): AccessibilityNodeInfo? {
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        for (w in windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = w.root ?: continue
            val p = root.packageName?.toString() ?: continue
            if (p == service.packageName) continue
            if (pkg == null || p == pkg) return root
        }
        return null
    }

    fun nodes(root: AccessibilityNodeInfo, limit: Int = 1500): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty() && out.size < limit) {
            val n = stack.removeLast()
            if (!n.isVisibleToUser) continue
            out += n
            for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let { stack.addLast(it) }
        }
        return out
    }

    /** Поле ввода сообщения: нижнее из видимых редактируемых. */
    fun findInput(root: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        nodes(root).filter { it.isEditable }.maxByOrNull { bounds(it).bottom }

    private val sendWords = listOf("отправить", "send", "надіслати")

    /** Кнопка «Отправить» (по id известных мессенджеров или по подписи). */
    fun findSend(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val all = nodes(root)
        val byId = all.firstOrNull {
            val id = it.viewIdResourceName.orEmpty()
            id.endsWith(":id/send") || id.endsWith(":id/send_button") || id.endsWith(":id/send_text") || id.endsWith(":id/btn_send") ||
                id.endsWith(":id/send_button_sms") || id.endsWith(":id/chat_send_button")
        }
        if (byId != null) return byId
        return all.filter {
            val label = (it.contentDescription ?: it.text)?.toString()?.lowercase().orEmpty()
            sendWords.any { w -> label == w || label.startsWith("$w ") || label.startsWith(w) } &&
                !label.contains("голос") && !label.contains("voice") && !label.contains("файл")
        }.maxByOrNull { bounds(it).bottom }
    }

    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Нажать узел или ближайшего нажимаемого предка. */
    fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            n = n.parent
            depth++
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun bounds(n: AccessibilityNodeInfo): Rect = Rect().also { n.getBoundsInScreen(it) }

    /** Вписать текст в поле открытого чата и отправить. @return null — отправлено, иначе причина. */
    suspend fun typeAndSend(service: AccessibilityService, pkg: String?, text: String?): String? {
        val root = waitForApp(service, pkg) ?: return "чат не открылся"
        delay(900) // чат дорисовывается
        val fresh = appRoot(service, pkg) ?: root
        if (text != null) {
            val input = findInput(fresh) ?: return "не нашёл поле для текста"
            if (!setText(input, text)) return "не удалось вписать текст"
            delay(350)
        }
        val now = appRoot(service, pkg) ?: fresh
        val send = findSend(now) ?: return "не нашёл кнопку «Отправить» — текст в поле, отправь сам"
        if (!click(send)) return "не удалось нажать «Отправить»"
        delay(700)
        val after = appRoot(service, pkg)?.let { findInput(it) }
        val left = after?.text?.toString().orEmpty()
        return if (text != null && left.isNotEmpty() && left.trim() == text.trim()) "текст остался в поле — проверь и отправь сам" else null
    }
}
