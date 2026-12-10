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
import com.foton.assistant.audio.VoiceLevel
import com.foton.assistant.core.OverlayCorner
import com.foton.assistant.core.Settings as FotonSettingsStore
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Окна поверх экрана: пиксельный круг и плашка с текстом.
 * Основной способ — TYPE_ACCESSIBILITY_OVERLAY (окно от службы спец. возможностей, отдельное разрешение не нужно),
 * запасной — TYPE_APPLICATION_OVERLAY при разрешении «Поверх других приложений».
 * Все методы вызывать с главного потока, кроме [setVoice].
 */
class OverlayManager(
    private val app: Context,
    private val settings: FotonSettingsStore,
    private val onTap: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var accessibility: AccessibilityService? = null

    private var wm: WindowManager? = null
    private var orbView: PixelOrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var bubbleView: TextBubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private val hideBubble = Runnable { removeBubble() }

    val isShowing: Boolean get() = orbView != null

    fun attachAccessibility(service: AccessibilityService?) {
        accessibility = service
    }

    /** Есть ли сейчас способ показать круг. */
    fun canShow(): Boolean = accessibility != null || Settings.canDrawOverlays(app)

    /** Показать круг с анимацией появления. @return false — показать нечем. */
    @SuppressLint("ClickableViewAccessibility")
    fun show(): Boolean {
        if (orbView != null) {
            orbView?.renderer?.let { if (it.mode == PixelOrbRenderer.Mode.DISAPPEARING || it.mode == PixelOrbRenderer.Mode.HIDDEN) it.show() }
            orbView?.startAnimation()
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
        return true
    }

    /** Скрыть круг: пиксели рассыпаются, потом окно убирается. */
    fun hide(onHidden: () -> Unit = {}) {
        removeBubble()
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
        removeBubble()
        removeOrb()
    }

    fun setVoice(v: VoiceLevel) {
        val input = orbView?.renderer?.voice ?: return
        input.level = v.level
        input.pitchHz = v.pitchHz
        input.speaking = v.speaking
    }

    fun setThinking(thinking: Boolean) {
        orbView?.renderer?.setThinking(thinking)
    }

    /** Текст рядом с кругом. durationMs = 0 — держать до следующего текста. */
    fun showText(text: String, kind: BubbleKind = BubbleKind.TEXT, durationMs: Long = autoDuration(text)) {
        val manager = wm ?: windowHost()?.first ?: return
        val type = orbParams?.type ?: windowHost()?.second ?: return
        main.removeCallbacks(hideBubble)
        val view = bubbleView ?: TextBubbleView(accessibility ?: app).also { v ->
            v.setOnClickListener { removeBubble() }
        }
        view.text = text
        view.setKind(kind)
        val params = bubbleParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "Foton text"
        }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(screen(manager).width(), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screen(manager).height(), View.MeasureSpec.AT_MOST),
        )
        placeBubble(manager, params, view.measuredWidth, view.measuredHeight)
        try {
            if (bubbleView == null) manager.addView(view, params) else manager.updateViewLayout(view, params)
            bubbleView = view
            bubbleParams = params
        } catch (_: Exception) {
            bubbleView = null
            bubbleParams = null
        }
        if (durationMs > 0) main.postDelayed(hideBubble, durationMs)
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
    }

    // ---------- Внутреннее ----------

    private fun windowHost(): Pair<WindowManager, Int>? {
        accessibility?.let {
            return it.getSystemService(WindowManager::class.java) to WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        if (Settings.canDrawOverlays(app)) {
            return app.getSystemService(WindowManager::class.java) to WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        return null
    }

    /** Окно кратно сетке, чтобы пиксели были одинаковыми. */
    private fun orbWindowPx(ctx: Context): Int {
        val density = ctx.resources.displayMetrics.density
        val circlePx = settings.current.overlaySizeDp * density
        val scale = max(1, (circlePx / PixelOrbRenderer.DIAMETER).roundToInt())
        return scale * PixelOrbRenderer.GRID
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

    private fun placeBubble(manager: WindowManager, params: WindowManager.LayoutParams, w: Int, h: Int) {
        val bounds = screen(manager)
        val orb = orbParams
        val gap = (8 * app.resources.displayMetrics.density).toInt()
        if (orb == null) {
            params.x = (bounds.width() - w) / 2
            params.y = bounds.height() - h - gap * 12
            return
        }
        val orbRightHalf = orb.x + orb.width / 2 > bounds.width() / 2
        val orbBottomHalf = orb.y + orb.height / 2 > bounds.height() / 2
        params.x = if (orbRightHalf) orb.x - w - gap else orb.x + orb.width + gap
        params.y = if (orbBottomHalf) orb.y + orb.height - h else orb.y
        params.x = params.x.coerceIn(0, max(0, bounds.width() - w))
        params.y = params.y.coerceIn(0, max(0, bounds.height() - h))
    }

    private fun removeOrb() {
        val view = orbView ?: return
        view.stopAnimation()
        runCatching { wm?.removeView(view) }
        orbView = null
        orbParams = null
        if (bubbleView == null) wm = null
    }

    private fun removeBubble() {
        main.removeCallbacks(hideBubble)
        val view = bubbleView ?: return
        runCatching { (wm ?: windowHost()?.first)?.removeView(view) }
        bubbleView = null
        bubbleParams = null
    }

    private fun autoDuration(text: String): Long = (4000L + text.length * 60L).coerceAtMost(15_000L)

    /** Касание — выключить Фотона; удержание и перетаскивание — двигать круг. */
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
                    // Касание вне круга (в прозрачном углу окна) игнорируем.
                    val r = v.width / 2f
                    if (hypot(e.x - r, e.y - r) > r) return false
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
                        bubbleView?.let { bv ->
                            bubbleParams?.let { bp ->
                                placeBubble(manager, bp, bv.width, bv.height)
                                runCatching { manager.updateViewLayout(bv, bp) }
                            }
                        }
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
