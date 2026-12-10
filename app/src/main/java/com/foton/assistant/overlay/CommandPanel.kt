package com.foton.assistant.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

enum class BubbleKind(val color: Int) {
    TEXT(0xFF6FB4FF.toInt()),
    STATUS(0xFF8A93B8.toInt()),
    ERROR(0xFFFF7A70.toInt()),
}

/**
 * Поле команды рядом с кругом: строка ввода («›» + текст) и над/под ней — ответ Фотона.
 * Enter — отправить, ↑/↓ — прошлые команды, Esc — выключить Фотона, «Назад» — отпустить клавиатуру.
 */
@SuppressLint("ViewConstructor")
class CommandPanel(
    context: Context,
    private val onSubmit: (String) -> Unit,
    private val onEscape: () -> Unit,
    private val onBack: () -> Unit,
    private val onKeystroke: () -> Unit,
    private val onTouchInside: () -> Unit,
    private val onTouchOutside: () -> Unit,
) : LinearLayout(context) {

    private val dp = resources.displayMetrics.density
    private val sent = ArrayList<String>()
    private var historyPos = -1

    private val inputFrame = GradientDrawable().apply {
        setColor(0xF20A0F22.toInt())
        cornerRadius = 4 * dp
        setStroke((1.5f * dp).toInt().coerceAtLeast(2), OrbPalette.BLUE[4])
    }
    private val replyFrame = GradientDrawable().apply {
        setColor(0xF20A0F22.toInt())
        cornerRadius = 4 * dp
        setStroke((1.5f * dp).toInt().coerceAtLeast(2), BubbleKind.TEXT.color)
    }

    private val prompt = TextView(context).apply {
        text = "›"
        setTextColor(OrbPalette.BLUE[5])
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        typeface = Typeface.create("monospace", Typeface.BOLD)
        setPadding(0, 0, (8 * dp).toInt(), (2 * dp).toInt())
    }

    val input: EditText = EditText(context).apply {
        background = null
        setTextColor(Color.WHITE)
        setHintTextColor(0xFF6E7799.toInt())
        hint = "Что сделать?"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
        textCursorDrawable = GradientDrawable().apply {
            setColor(OrbPalette.BLUE[5])
            setSize((2 * dp).toInt(), (20 * dp).toInt())
        }
    }

    private val inputRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = inputFrame
        val p = (14 * dp).toInt()
        setPadding(p, 0, p, 0)
        addView(prompt, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(input, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    private val reply = TextView(context).apply {
        background = replyFrame
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        val p = (12 * dp).toInt()
        setPadding(p, (9 * dp).toInt(), p, (10 * dp).toInt())
        maxLines = 12
        setLineSpacing(0f, 1.1f)
        visibility = GONE
    }

    /** Ответ над строкой ввода (круг внизу экрана) или под ней (круг вверху). */
    var replyAbove = true
        set(value) {
            if (field == value && childCount > 0) return
            field = value
            removeAllViews()
            val gap = (6 * dp).toInt()
            val replyLp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            val inputLp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            if (value) {
                replyLp.bottomMargin = gap
                addView(reply, replyLp); addView(inputRow, inputLp)
            } else {
                replyLp.topMargin = gap
                addView(inputRow, inputLp); addView(reply, replyLp)
            }
        }

    val inputRowHeight: Int get() = inputRow.measuredHeight
    val hasReply: Boolean get() = reply.visibility == VISIBLE

    init {
        orientation = VERTICAL
        replyAbove = true
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER
            if (actionId == EditorInfo.IME_ACTION_SEND || enter) {
                if (event == null || event.action == KeyEvent.ACTION_DOWN) submit()
                true
            } else {
                false
            }
        }
        input.setOnKeyListener { _, keyCode, e ->
            if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener keyCode == KeyEvent.KEYCODE_ESCAPE
            when (keyCode) {
                KeyEvent.KEYCODE_ESCAPE -> { onEscape(); true }
                KeyEvent.KEYCODE_DPAD_UP -> { recall(+1); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { recall(-1); true }
                KeyEvent.KEYCODE_NUMPAD_ENTER -> { submit(); true }
                else -> false
            }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (before != count) onKeystroke()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) onBack()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> { onTouchOutside(); return false }
            MotionEvent.ACTION_DOWN -> onTouchInside()
        }
        return super.dispatchTouchEvent(ev)
    }

    fun setAccent(color: Int) {
        inputFrame.setStroke((1.5f * dp).toInt().coerceAtLeast(2), color)
        inputRow.background = inputFrame
        prompt.setTextColor(color)
    }

    fun showReply(text: String, kind: BubbleKind) {
        reply.text = text
        replyFrame.setStroke((1.5f * dp).toInt().coerceAtLeast(2), kind.color)
        reply.background = replyFrame
        reply.setTextColor(if (kind == BubbleKind.STATUS) 0xFFB9C0DA.toInt() else Color.WHITE)
        reply.visibility = VISIBLE
    }

    fun clearReply() {
        reply.visibility = GONE
    }

    private fun submit() {
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        if (sent.lastOrNull() != text) sent += text
        if (sent.size > 50) sent.removeAt(0)
        historyPos = -1
        input.setText("")
        onSubmit(text)
    }

    private fun recall(dir: Int) {
        if (sent.isEmpty()) return
        historyPos = (historyPos + dir).coerceIn(-1, sent.size - 1)
        val text = if (historyPos < 0) "" else sent[sent.size - 1 - historyPos]
        input.setText(text)
        input.setSelection(text.length)
    }

}
