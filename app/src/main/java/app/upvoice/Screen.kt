package app.upvoice

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** Общий вид экранов приложения. */
abstract class Screen : Activity() {
    protected lateinit var p: Palette

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        p = Palette(this)
    }

    /** Показывает [v] на весь экран с отступами под системные панели и клавиатуру. */
    protected fun show(v: View) {
        v.setBackgroundColor(p.bg)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            v.setOnApplyWindowInsetsListener { me, i ->
                val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                me.setPadding(b.left, b.top, b.right, b.bottom)
                WindowInsets.CONSUMED
            }
        }
        setContentView(v)
    }

    protected fun scroll(col: View) = ScrollView(this).apply { clipToPadding = false; addView(col) }

    protected fun page() = column().apply { setPadding(dp(20), dp(20), dp(20), dp(32)) }

    protected fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    protected fun top(margin: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(margin) }

    protected fun label(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        setLineSpacing(0f, 1.1f)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    protected fun title(s: String) = label(s, 20f, p.text, bold = true).apply { isAccessibilityHeading = true }

    /** Заголовок экрана со стрелкой назад. */
    protected fun header(s: String) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(ImageButton(context).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = ColorStateList.valueOf(p.text)
            background = pill(null, 24)
            contentDescription = "Назад"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = -dp(12) })
        addView(label(s, 26f, p.text, bold = true).apply { isAccessibilityHeading = true }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4) })
    }

    protected fun action(s: String, click: () -> Unit, quiet: Boolean = false): TextView =
        label(s, 15f, if (quiet) p.text else p.onAccent, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(20), 0, dp(20), 0)
            background = pill(if (quiet) p.key else p.accent, 24)
            layoutParams = LinearLayout.LayoutParams(-2, -2)
            setOnClickListener { click() }
        }

    /** Кнопка выбора одного из нескольких. */
    protected fun choice(s: String, on: Boolean, click: () -> Unit) = label(s, 15f, if (on) p.onAccent else p.text, bold = on).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(16), 0, dp(16), 0)
        background = pill(if (on) p.accent else p.card, 24)
        isSelected = on
        setOnClickListener { click() }
    }

    protected fun toggle(s: String, on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
        text = s
        setTextColor(p.text)
        textSize = 16f
        minHeight = dp(48)
        isChecked = on
        setOnCheckedChangeListener { _, now -> change(now) }
    }

    protected fun card() = column().apply {
        background = pill(p.card, 20)
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    protected fun field(value: String, hint: String, type: Int = InputType.TYPE_CLASS_TEXT, changed: (String) -> Unit) = EditText(this).apply {
        inputType = type
        setText(value)
        this.hint = hint
        setHintTextColor(p.dim)
        setTextColor(p.text)
        textSize = 16f
        minHeight = dp(52)
        background = pill(p.card, 16)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) = changed(s.toString())
        })
    }

    protected companion object {
        const val PROMPT = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        const val ADDRESS = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        const val SECRET = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
}
