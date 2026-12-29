package app.upvoice

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import java.text.BreakIterator

/**
 * Буквы для правки текста в панели, когда обычную клавиатуру показать нельзя: открыта наша голосовая, а двух клавиатур
 * сразу Android не показывает.
 */
@SuppressLint("ViewConstructor")
class Keys(c: Context, private val p: Palette, private val edit: EditText) : LinearLayout(c) {
    private var lang = Prefs.lang
    private var signs = false
    /** Заглавные: нажали сами; null: как подсказывает текст. */
    private var shift: Boolean? = null
    private var upper = false
    private val letters = ArrayList<TextView>()
    private var shiftKey: View? = null

    var rowHeight = context.dp(48)
        set(v) { if (field != v) { field = v; fill() } }

    init {
        orientation = VERTICAL
        fill()
    }

    private fun fill() {
        removeAllViews()
        letters.clear()
        shiftKey = null
        val rows = if (signs) SIGNS else if (lang == Lang.RU) RUSSIAN else ENGLISH
        for ((i, row) in rows.withIndex()) {
            val line = LinearLayout(context)
            // короткий ряд ставим по центру, чтобы клавиши были одной ширины
            val side = (rows.maxOf { it.length } - row.length) / 2f
            if (i < 2 && side > 0) line.addView(View(context), LayoutParams(0, -1, side))
            if (i == 2 && !signs) shiftKey = icon(line, R.drawable.ic_shift, "Заглавные буквы", 1.5f) { shift = !upper; sync() }
            for (ch in row) text(line, ch.toString(), 1f, p.key) { type(it.text.toString()) }.also { if (!signs) letters += it }
            if (i == 2) icon(line, R.drawable.ic_backspace, "Стереть", 1.5f) { back() }.setOnLongClickListener { v ->
                val again = object : Runnable {
                    override fun run() { if (v.isPressed && isShown) { back(); v.postDelayed(this, 50) } }
                }
                again.run()
                true
            }
            if (i < 2 && side > 0) line.addView(View(context), LayoutParams(0, -1, side))
            addView(line, LayoutParams(-1, rowHeight))
        }
        val last = LinearLayout(context)
        text(last, if (signs) "АБВ" else "123", 1.5f, null) { signs = !signs; fill() }
        val other = lang.next()
        text(last, other.chip, 1.5f, null) { lang = other; signs = false; fill() }.contentDescription = "Буквы: ${other.title}"
        text(last, ",", 1f, p.key) { type(",") }
        text(last, " ", 4f, p.key) { type(" ") }.contentDescription = "Пробел"
        text(last, ".", 1f, p.key) { type(".") }
        icon(last, R.drawable.ic_enter, "Новая строка", 1.5f) { type("\n") }
        addView(last, LayoutParams(-1, rowHeight))
        upper = false
        sync()
    }

    /** Промежуток между клавишами тоже нажимается: он внутри клавиши. */
    private fun face(color: Int?): Drawable = InsetDrawable(context.pill(color, 8), context.dp(2), context.dp(3), context.dp(2), context.dp(3))

    private fun text(to: LinearLayout, s: String, weight: Float, color: Int?, click: (TextView) -> Unit) = TextView(context).apply {
        text = s
        gravity = Gravity.CENTER
        setTextColor(p.text)
        textSize = if (s.length > 1) 15f else 20f
        background = face(color)
        setOnClickListener { it.tick(); click(this) }
        to.addView(this, LayoutParams(0, -1, weight))
    }

    private fun icon(to: LinearLayout, image: Int, label: String, weight: Float, click: () -> Unit) = ImageButton(context).apply {
        setImageResource(image)
        imageTintList = ColorStateList.valueOf(p.text)
        background = face(null)
        contentDescription = label
        setOnClickListener { it.tick(); click() }
        to.addView(this, LayoutParams(0, -1, weight))
    }

    private fun type(s: String) {
        shift = null
        replace(minOf(edit.selectionStart, edit.selectionEnd), maxOf(edit.selectionStart, edit.selectionEnd), s)
    }

    private fun back() {
        val a = minOf(edit.selectionStart, edit.selectionEnd)
        val b = maxOf(edit.selectionStart, edit.selectionEnd)
        if (a < b) return replace(a, b, "")
        if (a <= 0) return
        // эмодзи из нескольких символов стирается целиком
        val from = BreakIterator.getCharacterInstance().run { setText(edit.text.toString()); preceding(a) }
        replace(from, a, "")
    }

    private fun replace(from: Int, to: Int, s: String) {
        if (from < 0) return
        edit.text.replace(from, to, s)
        edit.setSelection(from + s.length)
        sync()
    }

    /** Курсор или текст сменились: в начале предложения буквы заглавные. */
    fun sync() {
        val at = minOf(edit.selectionStart, edit.selectionEnd)
        val now = shift ?: (at >= 0 && TextUtils.getCapsMode(edit.text, at, TextUtils.CAP_MODE_SENTENCES) != 0)
        shiftKey?.background = face(if (now) p.key else null)
        if (now == upper) return
        upper = now
        for (v in letters) v.text = if (now) v.text.toString().uppercase() else v.text.toString().lowercase()
    }

    private companion object {
        val RUSSIAN = listOf("йцукенгшщзхъ", "фывапролджэё", "ячсмитьбю")
        val ENGLISH = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val SIGNS = listOf("1234567890", "@#№%&*-+=/", "«»\"():;!?")
    }
}
