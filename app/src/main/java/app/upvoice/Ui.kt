package app.upvoice

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup

/** Цвета как у Gboard: на Android 12+ системная палитра (Material You), раньше своя. */
class Palette(c: Context) {
    val dark = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val sys = Build.VERSION.SDK_INT >= 31
    private val pick = { light: Int, night: Int, l: Int, n: Int ->
        if (sys) c.getColor(if (dark) night else light) else if (dark) n else l
    }
    val bg = pick(android.R.color.system_neutral1_50, android.R.color.system_neutral1_900, 0xFFF4F7F5.toInt(), 0xFF171C1A.toInt())
    val card = pick(android.R.color.system_neutral1_0, android.R.color.system_neutral1_800, 0xFFFFFFFF.toInt(), 0xFF252B28.toInt())
    val key = pick(android.R.color.system_neutral2_100, android.R.color.system_neutral2_700, 0xFFE0E7E3.toInt(), 0xFF3B4440.toInt())
    val text = pick(android.R.color.system_neutral1_900, android.R.color.system_neutral1_50, 0xFF171C1A.toInt(), 0xFFF0F4F2.toInt())
    val dim = pick(android.R.color.system_neutral2_600, android.R.color.system_neutral2_300, 0xFF56625C.toInt(), 0xFFB4C0BA.toInt())
    val warn = if (dark) 0xFFFFB68A.toInt() else 0xFF9A4600.toInt()
    val accent = pick(android.R.color.system_accent1_600, android.R.color.system_accent1_200, 0xFF1F6B5C.toInt(), 0xFF8AD6C4.toInt())
    val onAccent = pick(android.R.color.system_accent1_0, android.R.color.system_accent1_800, 0xFFFFFFFF.toInt(), 0xFF05372D.toInt())
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

/** Фон со скруглением и откликом на нажатие; [color] null: виден только отклик. */
fun Context.pill(color: Int?, radiusDp: Int): Drawable {
    fun shape(c: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(radiusDp).toFloat() }
    return RippleDrawable(ColorStateList.valueOf(0x33808080), color?.let(::shape), shape(-1))
}

fun View.tick() = performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

/** Бегущие полоски громкости: видно, что телефон действительно слышит. */
class LevelView(c: Context, color: Int) : View(c) {
    private val levels = FloatArray(BARS)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; strokeCap = Paint.Cap.ROUND }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun push(level: Float) {
        System.arraycopy(levels, 1, levels, 0, BARS - 1)
        levels[BARS - 1] = level
        invalidate()
    }

    fun clear() {
        levels.fill(0f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val step = width / BARS.toFloat()
        paint.strokeWidth = step * 0.5f
        val mid = height / 2f
        val max = mid - paint.strokeWidth
        for (i in 0 until BARS) {
            val x = step * (i + 0.5f)
            val h = levels[i] * max
            canvas.drawLine(x, mid - h, x, mid + h, paint)
        }
    }

    private companion object { const val BARS = 32 }
}

/** Раскладывает детей в строки, перенося то, что не помещается. */
class FlowLayout(c: Context) : ViewGroup(c) {
    private val gap = c.dp(8)

    /** Проходит по местам детей и возвращает общую высоту. */
    private inline fun flow(width: Int, place: (View, Int, Int) -> Unit): Int {
        var x = 0; var y = 0; var row = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (x > 0 && x + v.measuredWidth > width) { x = 0; y += row + gap; row = 0 }
            place(v, x, y)
            x += v.measuredWidth + gap
            row = maxOf(row, v.measuredHeight)
        }
        return y + row
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        measureChildren(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(width, flow(width) { _, _, _ -> })
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        flow(r - l) { v, x, y -> v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight) }
    }
}
