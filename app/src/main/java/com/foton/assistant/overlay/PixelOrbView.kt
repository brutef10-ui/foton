package com.foton.assistant.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.View

/**
 * Показывает кадры [PixelOrbRenderer]: маленький bitmap растягивается без сглаживания.
 * Таймер кадров ~12.5 к/с работает, только пока круг виден.
 */
class PixelOrbView(context: Context, val renderer: PixelOrbRenderer = PixelOrbRenderer()) : View(context) {

    private val grid = PixelOrbRenderer.GRID
    private val bitmap: Bitmap = Bitmap.createBitmap(grid, grid, Bitmap.Config.ARGB_8888)
    private val src = Rect(0, 0, grid, grid)
    private val dst = Rect()
    private val paint = Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
        isDither = false
    }
    private var lastFrameAt = 0L
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastFrameAt).coerceIn(1, 250)) / 1000f
            lastFrameAt = now
            renderer.step(dt)
            bitmap.setPixels(renderer.pixels, 0, grid, 0, 0, grid, grid)
            invalidate()
            if (renderer.mode == PixelOrbRenderer.Mode.HIDDEN) {
                running = false
                return
            }
            postDelayed(this, PixelOrbRenderer.FRAME_MS)
        }
    }

    fun startAnimation() {
        if (running) return
        running = true
        lastFrameAt = SystemClock.uptimeMillis()
        removeCallbacks(tick)
        post(tick)
    }

    fun stopAnimation() {
        running = false
        removeCallbacks(tick)
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        dst.set(0, 0, width, height)
        canvas.drawBitmap(bitmap, src, dst, paint)
    }
}
