package app.upvoice

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import kotlin.math.abs

/**
 * Кнопка микрофона поверх любой клавиатуры. Когда клавиатура открыта, кнопка держится у её правого верхнего угла (там у
 * Gboard свой микрофон); её можно перетащить. Нажатие открывает [VoicePanel] на месте клавиатуры. Если коснуться текста,
 * панель переезжает над клавиатуру и забирает ввод себе ([typing]). Готовый текст вставляется в поле приложения.
 */
class BubbleService : AccessibilityService(), VoicePanel.Actions {
    private val main = Handler(Looper.getMainLooper())
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private var pending = false
    private val update = Runnable { pending = false; refresh() }
    private val settled = Runnable { refresh() }
    private val lost = Runnable { panel?.finish() }
    private val dock = Runnable { docking = false; place(null) }

    @android.annotation.TargetApi(33)
    override fun onCreateInputMethod() = object : android.accessibilityservice.InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            if (!restarting) editor++
            schedule()
        }

        override fun onFinishInput() {
            super.onFinishInput()
            editor++
        }
    }

    private var bubble: View? = null
    private var panel: VoicePanel? = null
    private var keyboard: Rect? = null
    private var dragging = false
    private var losing = false
    private var docking = false

    /** Клавиатура сейчас пишет в панель, а не в приложение. */
    private var typing = false

    /** Меняется, когда фокус уходит в другое поле. */
    private var editor = 0
    private var target: Target? = null

    /** Текст, который ждёт возвращения в поле приложения, см. [insertWhenBack]. */
    private var waiting: String? = null

    /** Поле, где начали говорить: надиктованное должно попасть только туда. */
    private class Target(val editor: Int, val node: AccessibilityNodeInfo?, val info: EditorInfo?)

    private fun focused(): AccessibilityNodeInfo? = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    /** Поле приложения, с которым сейчас связан ввод (Android 13+). */
    private fun appEditor(): EditorInfo? = if (Build.VERSION.SDK_INT < 33) null else
        inputMethod?.takeIf { it.currentInputStarted && it.currentInputConnection != null }
            ?.currentInputEditorInfo?.takeIf { it.privateImeOptions != VoicePanel.EDITOR }

    override fun onServiceConnected() {
        current = this
        schedule()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) = schedule()

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        hideBubble() // пересоздать с новыми цветами и на новом месте
        schedule()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        current = null
        main.removeCallbacksAndMessages(null)
        (waiting ?: panel?.text)?.takeIf { it.isNotEmpty() }?.let { copyInstead(it, "Кнопка UpVoice отключена, текст скопирован") }
        waiting = null
        closePanel()
        hideBubble()
        return super.onUnbind(intent)
    }

    /** События идут пачками, а клавиатура выезжает с анимацией: смотрим сразу и ещё раз, когда всё встало на место. */
    private fun schedule() {
        if (!pending) {
            pending = true
            main.postDelayed(update, 60)
        }
        main.removeCallbacks(settled)
        main.postDelayed(settled, 400)
    }

    private fun refresh() {
        val now = findKeyboard()
        keyboard = now
        val open = panel
        when {
            open != null -> {
                hideBubble()
                if (now != null) {
                    losing = false
                    docking = false
                    main.removeCallbacks(lost)
                    main.removeCallbacks(dock)
                    place(now)
                } else if (typing) {
                    if (!docking) main.postDelayed(dock, 500) // клавиатура могла пропасть на миг, пока меняет поле
                    docking = true
                } else if (open.active) {
                    if (!losing) main.postDelayed(lost, 700) // клавиатуру убрали: заканчиваем и не теряем сказанное
                    losing = true
                } else {
                    closePanel()
                }
            }
            now == null || isPassword() -> hideBubble()
            !dragging -> showBubble(now)
        }
    }

    private fun findKeyboard(): Rect? {
        val ime = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        if (ime.startsWith("$packageName/")) return null // своя голосовая клавиатура
        val r = Rect()
        windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.getBoundsInScreen(r) ?: return null
        return r.takeIf { it.height() > dp(100) }
    }

    /** Верим любому из двух источников: приложения заполняют их не всегда. */
    private fun isPassword(): Boolean {
        val type = if (Build.VERSION.SDK_INT >= 33) inputMethod?.currentInputEditorInfo?.inputType else null
        return type != null && isPasswordType(type) || focused()?.isPassword == true
    }

    // ---- кнопка ----

    private fun overlay(w: Int, h: Int) = LayoutParams(
        w, h, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        else LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
    }

    private fun showBubble(kb: Rect) {
        val size = dp(SIZE)
        // место могло быть сохранено при другой ориентации экрана
        val x = (kb.right - size - dp(Prefs.sp.getInt("bubble_right", 4))).coerceIn(kb.left, maxOf(kb.left, kb.right - size))
        val y = (kb.top + dp(Prefs.sp.getInt("bubble_top", 1))).coerceIn(dp(32), maxOf(dp(32), kb.bottom - size))
        val old = bubble
        if (old == null) {
            val v = makeBubble()
            val lp = overlay(size, size).apply { this.x = x; this.y = y }
            wm.addView(v, lp)
            bubble = v
        } else {
            val lp = old.layoutParams as LayoutParams
            if (lp.x != x || lp.y != y) {
                lp.x = x
                lp.y = y
                wm.updateViewLayout(old, lp)
            }
        }
    }

    private fun hideBubble() {
        bubble?.let(wm::removeView)
        bubble = null
        dragging = false
    }

    @SuppressLint("ClickableViewAccessibility") // нажатие без перетаскивания проходит через performClick
    private fun makeBubble() = ImageView(this).apply {
        val p = Palette(this@BubbleService)
        setImageResource(R.drawable.ic_mic)
        imageTintList = ColorStateList.valueOf(p.onAccent)
        background = pill(p.accent, SIZE / 2)
        setPadding(dp(9), dp(9), dp(9), dp(9))
        contentDescription = "Диктовать через UpVoice"
        setOnClickListener { it.tick(); openPanel() }

        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        setOnTouchListener { v, e ->
            val lp = v.layoutParams as LayoutParams
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    v.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && maxOf(abs(dx), abs(dy)) > slop) { dragging = true; v.isPressed = false }
                    if (dragging) {
                        lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt()
                        wm.updateViewLayout(v, lp)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    if (dragging) savePosition(lp) else if (e.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                    dragging = false
                    schedule()
                }
            }
            true
        }
    }

    /** Место запоминается относительно клавиатуры, чтобы кнопка ездила вместе с ней. */
    private fun savePosition(lp: LayoutParams) {
        val kb = keyboard ?: return
        val d = resources.displayMetrics.density
        val right = (kb.right - lp.x - lp.width).coerceIn(0, maxOf(0, kb.width() - lp.width))
        val top = (lp.y - kb.top).coerceIn(-kb.top + dp(32), maxOf(0, kb.height() - lp.height))
        Prefs.sp.edit().putInt("bubble_right", (right / d).toInt()).putInt("bubble_top", (top / d).toInt()).apply()
    }

    // ---- панель ----

    private fun openPanel() {
        val kb = keyboard ?: return
        if (!Dictation.canRecord(this)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        hideBubble()
        losing = false
        typing = false
        target = Target(editor, focused(), appEditor())
        val v = VoicePanel(this, this)
        wm.addView(v, panelParams(kb))
        panel = v
        v.start()
    }

    /** [kb]: где клавиатура; null, если её нет (бывает только при правке). */
    private fun panelParams(kb: Rect?): LayoutParams {
        val screen = Rect()
        var bottomInset = 0
        if (Build.VERSION.SDK_INT >= 30) {
            val m = wm.maximumWindowMetrics
            screen.set(m.bounds)
            // над клавиатурой не закрывать «назад» и «домой», а без неё ещё и полоску жестов
            val bars = if (kb == null) WindowInsets.Type.navigationBars() else WindowInsets.Type.tappableElement()
            bottomInset = m.windowInsets.getInsets(bars).bottom
        } else {
            val size = android.graphics.Point()
            @Suppress("DEPRECATION") wm.defaultDisplay.getSize(size)
            screen.set(0, 0, size.x, size.y)
        }
        val place = kb ?: Rect(screen.left, screen.bottom, screen.right, screen.bottom)
        val bottom = if (typing && kb != null) kb.top else if (Build.VERSION.SDK_INT >= 30 || kb == null)
            minOf(if (kb == null) screen.bottom else kb.bottom, screen.bottom - bottomInset) else kb.bottom
        val height = if (typing) minOf(dp(TYPING_HEIGHT), maxOf(bottom - dp(32), dp(180))) else maxOf(bottom - place.top, dp(236))
        return overlay(place.width(), height).apply {
            x = place.left
            y = maxOf(0, bottom - height)
            if (typing) {
                flags = flags and LayoutParams.FLAG_NOT_FOCUSABLE.inv() or LayoutParams.FLAG_NOT_TOUCH_MODAL
                softInputMode = LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            }
        }
    }

    private fun place(kb: Rect?) {
        val v = panel ?: return
        val old = v.layoutParams as LayoutParams
        val lp = panelParams(kb)
        if (lp.x != old.x || lp.y != old.y || lp.height != old.height || lp.width != old.width || lp.flags != old.flags) wm.updateViewLayout(v, lp)
    }

    private fun closePanel() {
        main.removeCallbacks(lost)
        main.removeCallbacks(dock)
        losing = false
        docking = false
        typing = false
        val v = panel ?: return
        panel = null
        v.stopNow()
        wm.removeView(v)
    }

    override fun close() {
        closePanel()
        schedule()
    }

    override val canType get() = true

    override fun type() {
        if (!typing) {
            typing = true
            place(keyboard)
        }
        panel?.showKeyboard()
    }

    override fun settings() = startActivity(Intent(this, AiActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /** Открылись настройки ИИ: панель не должна их закрывать. */
    fun park() { panel?.park() }

    override fun insert(text: String) {
        val t = target
        val typed = typing
        val same = !typed && t != null && findKeyboard() != null && !isPassword() && sameField(t)
        close()
        when {
            text.isEmpty() -> Unit
            typed && t != null -> {
                waiting = text
                insertWhenBack(t, text, SystemClock.uptimeMillis() + 1500)
            }
            !same || !commit(text) -> copyInstead(text)
            else -> putAway()
        }
    }

    /** Ввод не уходил из приложения. Счётчика мало: в Compose и на веб-страницах разные поля делят одну связь с клавиатурой. */
    private fun sameField(t: Target): Boolean {
        if (t.node != null) return t.node == focused() && (Build.VERSION.SDK_INT < 33 || t.editor == editor)
        return Build.VERSION.SDK_INT >= 33 && t.editor == editor
    }

    /** После правки ввод возвращается из панели в приложение не сразу: ждём, пока снова оживёт то самое поле. */
    private fun insertWhenBack(t: Target, text: String, until: Long) {
        val late = SystemClock.uptimeMillis() > until
        val done = panel == null && returned(t, late) && commit(text)
        if (!done && !late && panel == null) {
            main.postDelayed({ insertWhenBack(t, text, until) }, 50)
            return
        }
        waiting = null
        if (done) putAway() else copyInstead(text)
    }

    /** Прячет клавиатуру после вставки, если так настроено. «Назад» при открытой клавиатуре только закрывает её. */
    private fun putAway() {
        if (!Prefs.keyboardAfter) main.postDelayed({ if (panel == null && findKeyboard() != null) performGlobalAction(GLOBAL_ACTION_BACK) }, 300)
    }

    /**
     * Снова ли ввод в поле [t]. Если приложение не показывает свои поля службе, уверенности нет: текст пойдёт в буфер.
     * [late]: дольше не ждём, прямого ввода уже не будет, но в то же самое поле можно вставить и через буфер.
     */
    private fun returned(t: Target, late: Boolean): Boolean {
        if (t.node == null || t.node != focused() || isPassword()) return false
        if (Build.VERSION.SDK_INT < 33) return true
        val now = appEditor() ?: return late
        val was = t.info ?: return true
        return now.packageName == was.packageName && now.fieldId == was.fieldId && now.inputType == was.inputType
    }

    /** Вставляет текст на место курсора. */
    private fun commit(text: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            val ic = inputMethod?.currentInputConnection
            if (ic != null && appEditor() != null) {
                val s = ic.getSurroundingText(40, 0, 0)
                val before = s?.run { this.text.take(maxOf(0, minOf(selectionStart, selectionEnd))) }
                ic.commitText(fitAfter(before, text), 1, null)
                val e = editor
                main.postDelayed({ if (e == editor) checkInserted(text) }, 400)
                return true
            }
        }
        // до Android 13 прямого ввода нет, поэтому через буфер обмена: так сохраняется остальное содержимое поля
        val node = focused()?.takeIf { it.isEditable } ?: return false
        val cursor = minOf(node.textSelectionStart, node.textSelectionEnd)
        val before = when {
            node.isShowingHintText -> ""
            cursor < 0 -> null
            else -> node.text?.takeIf { cursor <= it.length }?.subSequence(0, cursor)
        }
        copy(fitAfter(before, text))
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    /** Система не сообщает, приняло ли поле текст. Если его там нет, он остаётся в буфере обмена. */
    private fun checkInserted(text: String) {
        if (Build.VERSION.SDK_INT < 33 || appEditor() == null) return
        val s = inputMethod?.currentInputConnection?.getSurroundingText(text.length + 40, 0, 0) ?: return
        if (s.text.isEmpty() && text.length > 200) return // очень длинный текст поле может и не отдать
        if (text.takeLast(8) !in s.text.toString()) copyInstead(text, "Если текст не появился, вставьте его вручную: он скопирован")
    }

    companion object {
        private const val SIZE = 42
        private const val TYPING_HEIGHT = 236

        /** Работающая служба, если она включена. */
        var current: BubbleService? = null
            private set
    }
}
