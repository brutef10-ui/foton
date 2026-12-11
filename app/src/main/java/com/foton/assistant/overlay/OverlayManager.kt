package com.foton.assistant.overlay

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import com.foton.assistant.core.OverlayCorner
import com.foton.assistant.core.Settings as FotonSettingsStore
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Окна поверх экрана: пиксельный круг и рядом поле команды с ответом.
 * Основной способ — TYPE_ACCESSIBILITY_OVERLAY (окно от службы спец. возможностей, отдельное разрешение не нужно),
 * запасной — TYPE_APPLICATION_OVERLAY при разрешении «Поверх других приложений».
 *
 * Поле забирает клавиатуру при появлении и при касании; касание вне поля отдаёт клавиатуру
 * приложению под ним. Все методы — с главного потока.
 */
class OverlayManager(
    private val app: Context,
    private val settings: FotonSettingsStore,
    private val onTap: () -> Unit,
    private val onCommand: (String) -> Unit,
    private val onEscape: () -> Unit,
    private val onActivity: () -> Unit,
    private val onNewDialog: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var accessibility: AccessibilityService? = null

    private var wm: WindowManager? = null
    private var orbView: PixelOrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var panel: CommandPanel? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private val hideReply = Runnable { panel?.clearReply(); relayoutPanel() }
    private var accent = OrbPalette.BLUE[4]
    private var thinking = false
    private val restoreAccent = Runnable { applyAccent() }

    val isShowing: Boolean get() = orbView != null

    /** Поле сейчас принимает ввод с клавиатуры. */
    val inputFocused: Boolean get() = panel?.hasWindowFocus() == true

    fun attachAccessibility(service: AccessibilityService?) {
        accessibility = service
    }

    fun canShow(): Boolean = accessibility != null || Settings.canDrawOverlays(app)

    /** Показать круг (анимация появления) и поле ввода. @return false — показать нечем. */
    fun show(): Boolean {
        if (orbView != null) {
            orbView?.renderer?.let { if (it.mode == PixelOrbRenderer.Mode.DISAPPEARING || it.mode == PixelOrbRenderer.Mode.HIDDEN) it.show() }
            orbView?.startAnimation()
            if (panel == null) addPanel()
            focusInput()
            return true
        }
        val (manager, type) = windowHost() ?: return false
        val ctx = accessibility ?: app
        val view = PixelOrbView(ctx)
        val sizePx = orbWindowPx(ctx)
        val params = WindowManager.LayoutParams(
            sizePx, sizePx, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "Foton orb"
        }
        placeOrb(manager, params)
        view.setOnTouchListener(OrbTouch(manager, view, params))
        try {
            manager.addView(view, params)
        } catch (e: Exception) {
            return false
        }
        wm = manager
        orbView = view
        orbParams = params
        view.renderer.show()
        view.startAnimation()
        addPanel()
        return true
    }

    /** Скрыть: поле исчезает сразу, круг гаснет анимацией, потом окно убирается. */
    fun hide(onHidden: () -> Unit = {}) {
        removePanel()
        val view = orbView ?: run { onHidden(); return }
        view.renderer.hide {
            main.post {
                removeOrb()
                onHidden()
            }
        }
        view.startAnimation()
    }

    /** Немедленно убрать всё (служба отключена). */
    fun removeAll() {
        removePanel()
        removeOrb()
    }

    fun setThinking(value: Boolean) {
        thinking = value
        orbView?.renderer?.setThinking(value)
        applyAccent()
    }

    /** Итог команды: вспышка круга и цвет рамки на секунду. */
    fun flash(ok: Boolean) {
        orbView?.renderer?.flash(ok)
        if (!ok) {
            setAccentColor(OrbPalette.RED[4])
            main.removeCallbacks(restoreAccent)
            main.postDelayed(restoreAccent, 1200)
        }
    }

    /** Текст над/под полем. durationMs = 0 — держать до следующего текста. */
    fun showText(text: String, kind: BubbleKind = BubbleKind.TEXT, durationMs: Long = autoDuration(text)) {
        val p = panel ?: return
        main.removeCallbacks(hideReply)
        p.showReply(text, kind)
        relayoutPanel()
        if (durationMs > 0) main.postDelayed(hideReply, durationMs)
    }

    /** Вопрос «Да/Нет» у поля. Нет окна — ответ «нет». */
    suspend fun ask(question: String): Boolean {
        val p = panel ?: return false
        main.removeCallbacks(hideReply)
        focusInput()
        return suspendCancellableCoroutine { cont ->
            p.ask(question) { ok -> if (cont.isActive) cont.resume(ok) }
            relayoutPanel()
            cont.invokeOnCancellation { main.post { panel?.cancelAsk() } }
        }
    }

    /** Забрать клавиатуру в поле (появление, касание поля, повтор сочетания). */
    fun focusInput() {
        val p = panel ?: return
        val params = panelParams ?: return
        val manager = wm ?: return
        if (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            runCatching { manager.updateViewLayout(p, params) }
        }
        p.input.requestFocus()
        p.input.post {
            p.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(p.input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    /** Отдать клавиатуру приложению под полем. */
    fun releaseInput() {
        val p = panel ?: return
        val params = panelParams ?: return
        if (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0) return
        p.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(p.windowToken, 0)
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        runCatching { wm?.updateViewLayout(p, params) }
        p.input.clearFocus()
    }

    /** Размер/угол поменялись в настройках. */
    fun applySettings() {
        val manager = wm ?: return
        val view = orbView ?: return
        val params = orbParams ?: return
        val size = orbWindowPx(view.context)
        params.width = size
        params.height = size
        placeOrb(manager, params)
        runCatching { manager.updateViewLayout(view, params) }
        relayoutPanel()
    }

    // ---------- Внутреннее ----------

    private fun addPanel() {
        val manager = wm ?: return
        val orb = orbParams ?: return
        val ctx = accessibility ?: app
        val view = CommandPanel(
            ctx,
            onSubmit = { text ->
                onActivity()
                onCommand(text)
            },
            onEscape = onEscape,
            onBack = { releaseInput() },
            onKeystroke = {
                onActivity()
                orbView?.renderer?.keystroke()
            },
            onTouchInside = { focusInput() },
            onTouchOutside = { releaseInput() },
            onNewDialog = onNewDialog,
        )
        val params = WindowManager.LayoutParams(
            panelWidthPx(manager), WindowManager.LayoutParams.WRAP_CONTENT, orb.type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "Foton input"
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }
        panel = view
        panelParams = params
        applyAccent()
        placePanel(manager, view, params)
        try {
            manager.addView(view, params)
        } catch (_: Exception) {
            panel = null
            panelParams = null
            return
        }
        view.input.requestFocus()
    }

    private fun relayoutPanel() {
        val manager = wm ?: return
        val view = panel ?: return
        val params = panelParams ?: return
        params.width = panelWidthPx(manager)
        placePanel(manager, view, params)
        runCatching { manager.updateViewLayout(view, params) }
    }

    private fun applyAccent() {
        setAccentColor(if (thinking) OrbPalette.VIOLET[5] else OrbPalette.BLUE[5])
    }

    private fun setAccentColor(color: Int) {
        accent = color
        panel?.setAccent(color)
    }

    private fun windowHost(): Pair<WindowManager, Int>? {
        accessibility?.let {
            return it.getSystemService(WindowManager::class.java) to WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        if (Settings.canDrawOverlays(app)) {
            return app.getSystemService(WindowManager::class.java) to WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        return null
    }

    /** Окно кратно сетке, чтобы все пиксели были одинаковыми. */
    private fun orbWindowPx(ctx: Context): Int = orbScale(ctx) * PixelOrbRenderer.GRID

    private fun orbScale(ctx: Context): Int {
        val circlePx = settings.current.overlaySizeDp * ctx.resources.displayMetrics.density
        return max(1, (circlePx / PixelOrbRenderer.DIAMETER).roundToInt())
    }

    private fun panelWidthPx(manager: WindowManager): Int {
        val dp = app.resources.displayMetrics.density
        val orbW = orbParams?.width ?: 0
        return min((440 * dp).toInt(), screen(manager).width() - orbW - (48 * dp).toInt()).coerceAtLeast((200 * dp).toInt())
    }

    private fun screen(manager: WindowManager): Rect = manager.currentWindowMetrics.bounds

    private fun placeOrb(manager: WindowManager, params: WindowManager.LayoutParams) {
        val s = settings.current
        val bounds = screen(manager)
        val margin = (24 * app.resources.displayMetrics.density).toInt()
        if (s.overlayX >= 0 && s.overlayY >= 0) {
            params.x = s.overlayX.coerceIn(0, max(0, bounds.width() - params.width))
            params.y = s.overlayY.coerceIn(0, max(0, bounds.height() - params.height))
            return
        }
        val right = bounds.width() - params.width - margin
        val bottom = bounds.height() - params.height - margin * 3
        when (s.overlayCorner) {
            OverlayCorner.BOTTOM_RIGHT -> { params.x = right; params.y = bottom }
            OverlayCorner.BOTTOM_LEFT -> { params.x = margin; params.y = bottom }
            OverlayCorner.TOP_RIGHT -> { params.x = right; params.y = margin * 3 }
            OverlayCorner.TOP_LEFT -> { params.x = margin; params.y = margin * 3 }
        }
    }

    /** Поле — сбоку от круга, по его центру; ответ растёт от края экрана внутрь. */
    private fun placePanel(manager: WindowManager, view: CommandPanel, params: WindowManager.LayoutParams) {
        val bounds = screen(manager)
        val orb = orbParams ?: return
        val dp = app.resources.displayMetrics.density
        val inset = (PixelOrbRenderer.GRID - PixelOrbRenderer.DIAMETER) / 2 * orbScale(view.context)
        val gap = (6 * dp).toInt()
        val orbCx = orb.x + orb.width / 2
        val orbCy = orb.y + orb.height / 2
        val rightHalf = orbCx > bounds.width() / 2
        val bottomHalf = orbCy > bounds.height() / 2
        view.replyAbove = bottomHalf
        view.measure(
            View.MeasureSpec.makeMeasureSpec(params.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(bounds.height(), View.MeasureSpec.AT_MOST),
        )
        val h = view.measuredHeight
        val rowH = view.inputRowHeight
        params.x = if (rightHalf) orb.x + inset - gap - params.width else orb.x + orb.width - inset + gap
        params.y = if (bottomHalf) orbCy + rowH / 2 - h else orbCy - rowH / 2
        params.x = params.x.coerceIn(0, max(0, bounds.width() - params.width))
        params.y = params.y.coerceIn(0, max(0, bounds.height() - h))
    }

    private fun removeOrb() {
        val view = orbView ?: return
        view.stopAnimation()
        runCatching { wm?.removeView(view) }
        orbView = null
        orbParams = null
        if (panel == null) wm = null
    }

    private fun removePanel() {
        main.removeCallbacks(hideReply)
        main.removeCallbacks(restoreAccent)
        val view = panel ?: return
        view.cancelAsk()
        runCatching {
            view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
        }
        runCatching { (wm ?: windowHost()?.first)?.removeView(view) }
        panel = null
        panelParams = null
    }

    private fun autoDuration(text: String): Long = (6000L + text.length * 70L).coerceAtMost(20_000L)

    /** Касание — выключить Фотона; удержание и перетаскивание — двигать круг (поле едет следом). */
    private inner class OrbTouch(
        private val manager: WindowManager,
        private val view: View,
        private val params: WindowManager.LayoutParams,
    ) : View.OnTouchListener {
        private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        private val longPress = ViewConfiguration.getLongPressTimeout().toLong().coerceAtMost(350L)
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var downAt = 0L
        private var dragging = false
        private var moved = false
        private val startDrag = Runnable {
            dragging = true
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Касание вне шара (в прозрачном углу окна) игнорируем.
                    val r = v.width / 2f * PixelOrbRenderer.DIAMETER / PixelOrbRenderer.GRID
                    if (hypot(e.x - v.width / 2f, e.y - v.height / 2f) > r * 1.1f) return false
                    downX = e.rawX; downY = e.rawY
                    startX = params.x; startY = params.y
                    downAt = SystemClock.uptimeMillis()
                    dragging = false
                    moved = false
                    v.postDelayed(startDrag, longPress)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true
                        v.removeCallbacks(startDrag)
                    }
                    if (dragging) {
                        val b = screen(manager)
                        params.x = (startX + dx).toInt().coerceIn(0, max(0, b.width() - params.width))
                        params.y = (startY + dy).toInt().coerceIn(0, max(0, b.height() - params.height))
                        runCatching { manager.updateViewLayout(view, params) }
                        relayoutPanel()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(startDrag)
                    if (dragging) {
                        settings.update { it.copy(overlayX = params.x, overlayY = params.y) }
                    } else if (!moved && SystemClock.uptimeMillis() - downAt < longPress) {
                        onTap()
                    }
                    dragging = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(startDrag)
                    dragging = false
                }
            }
            return true
        }
    }
}
