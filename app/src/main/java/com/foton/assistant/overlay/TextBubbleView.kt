package com.foton.assistant.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.widget.TextView

/** Окно ответа рядом с кругом: тёмная плашка с пиксельной рамкой. */
class TextBubbleView(context: Context) : TextView(context) {
    private val density = resources.displayMetrics.density
    private val frame = GradientDrawable().apply {
        setColor(0xF00B1024.toInt())
        cornerRadius = 3 * density
        setStroke((2 * density).toInt(), 0xFF3D86F0.toInt())
    }

    init {
        background = frame
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        val pad = (12 * density).toInt()
        setPadding(pad, pad - 2, pad, pad)
        maxWidth = (440 * density).toInt()
        maxLines = 10
        setLineSpacing(0f, 1.1f)
    }

    fun setKind(kind: BubbleKind) {
        frame.setStroke((2 * density).toInt(), kind.color)
        background = frame
    }
}

enum class BubbleKind(val color: Int) {
    TEXT(0xFF3D86F0.toInt()),
    STATUS(0xFF8A93B8.toInt()),
    ERROR(0xFFE0564F.toInt()),
}
