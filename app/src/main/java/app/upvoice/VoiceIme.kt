package app.upvoice

import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout

/**
 * Запасной способ, без специальных возможностей: отдельная голосовая клавиатура. Открылась, сразу слушает, вставила
 * текст и вернула прежнюю клавиатуру.
 */
class VoiceIme : InputMethodService(), VoicePanel.Actions {
    private var panel: VoicePanel? = null

    /** Номер поля ввода: надиктованное должно попасть только туда, где начали говорить. */
    private var editor = 0
    private var target = 0
    private var field = emptyList<Any?>()
    /** Уже вернули обычную клавиатуру: система ещё пришлёт прощальные события, второй раз переключать нечего. */
    private var left = false
    private val main = Handler(Looper.getMainLooper())
    private val leaveLater = Runnable { leave() }

    override fun onCreateInputView(): View {
        // при повороте экрана система просит новый вид, а запись должна продолжаться
        val v = panel?.takeIf { it.active } ?: VoicePanel(this, this)
        (v.parent as? ViewGroup)?.removeView(v)
        panel = v
        return FrameLayout(this).apply {
            setBackgroundColor(Palette(context).bg)
            addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
            v.fit()
            if (Build.VERSION.SDK_INT >= 30) setOnApplyWindowInsetsListener { me, i ->
                me.setPadding(0, 0, 0, i.getInsets(WindowInsets.Type.systemBars()).bottom)
                i
            }
        }
    }

    override fun onEvaluateFullscreenMode() = false

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        // Compose и веб-страницы переключают поля без новой связи, отличаем их по описанию поля
        val now = listOf(info?.packageName, info?.fieldId, info?.inputType)
        if (!restarting || now != field) editor++
        field = now
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        left = false
        main.removeCallbacks(leaveLater)
        if (!restarting && panel?.active == false) listen()
    }

    private fun listen() {
        target = editor
        panel?.start()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        main.post { panel?.takeIf { it.active }?.finish() } // когда уже ясно, спрятали клавиатуру или открыли другое поле
    }

    /** Клавиатуру убрали: в следующий раз должна открыться обычная, а не эта. */
    override fun onWindowHidden() {
        super.onWindowHidden()
        if (panel?.active != true) leave()
    }

    override fun onDestroy() {
        panel?.takeIf { it.active }?.finish() // результат уйдёт в буфер обмена
        super.onDestroy()
    }

    override fun insert(text: String) {
        val shown = isInputViewShown
        val sameField = shown && target == editor && !isPasswordType(currentInputEditorInfo?.inputType ?: 0)
        var inserted = false
        if (text.isNotEmpty()) {
            val ic = currentInputConnection
            inserted = sameField && ic != null && ic.commitText(fitAfter(ic.getTextBeforeCursor(40, 0), text), 1)
            if (!inserted) applicationContext.copyInstead(text)
        }
        when {
            inserted && !Prefs.keyboardAfter -> {
                requestHideSelf(0) // обычную вернём, когда спрячемся: см. onWindowHidden
                main.postDelayed(leaveLater, 700)
            }
            sameField -> leave()
            shown -> listen() // за это время открыли другое поле
            else -> leave()
        }
    }

    /** Вместо обычной клавиатуры открыта эта, поэтому буквы для правки панель показывает свои. */
    override val canType get() = false

    override fun type() = Unit

    override fun settings() {
        panel?.park()
        startActivity(Intent(this, AiActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun close() = leave()

    /** Возвращает прежнюю клавиатуру, а если система её не помнит, другую обычную. Списка клавиатур не показывает никогда. */
    private fun leave() {
        if (left) return
        left = true
        if (switchToPreviousInputMethod()) return
        val other = usualKeyboard()
        if (other != null) switchInputMethod(other.id) else requestHideSelf(0)
    }

    /** Gboard, если включён, иначе первая клавиатура, где можно печатать. */
    fun usualKeyboard(): InputMethodInfo? = getSystemService(InputMethodManager::class.java).enabledInputMethodList
        .filter { k -> k.packageName != packageName && (0 until k.subtypeCount).any { k.getSubtypeAt(it).mode == "keyboard" } }
        .let { l -> l.firstOrNull { it.packageName == "com.google.android.inputmethod.latin" } ?: l.firstOrNull() }
}
