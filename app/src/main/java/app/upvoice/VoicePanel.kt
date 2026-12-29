package app.upvoice

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * Панель диктовки. Текст лежит в обычном поле: пока идёт запись, его дописывает [Dictation], на паузе его можно править
 * клавиатурой (обычной или своей, [Keys]), продолжить голосом с места курсора или отдать на обработку ИИ.
 */
@SuppressLint("ViewConstructor")
class VoicePanel(c: Context, private val actions: Actions) :
    LinearLayout(ContextThemeWrapper(c, R.style.Theme_UpVoice)), Dictation.Listener {

    interface Actions {
        /** Текст готов (или его нет, тогда он пустой). */
        fun insert(text: String)
        fun close()
        /** Можно ли показать рядом с панелью обычную клавиатуру. */
        val canType: Boolean
        /** Показать обычную клавиатуру для правки текста в панели. */
        fun type()
        /** Открыть настройки ИИ. Текст панели не должен пропасть, см. [park]. */
        fun settings()
    }

    /** Что сделать, когда последний кусок речи распознан. */
    private enum class Next { STAY, INSERT, PROCESS, PARK }

    private val p = Palette(context)
    private val edit = Editor(context)
    private val status = TextView(context)
    private val list = ScrollView(context)
    private val keys = Keys(context, p, edit)
    private val level = LevelView(context, p.accent)
    private val resume = TextView(context)
    private val chip = TextView(context)
    private val style = TextView(context)
    private val expand = button(R.drawable.ic_more, "Все варианты обработки", null, p.text) { showList(list.visibility != VISIBLE) }
    private val topRow: View
    private val undoButton = button(R.drawable.ic_undo, "Вернуть прежний текст", null, p.text) { step { history.undo(it) } }
    private val redoButton = button(R.drawable.ic_undo, "Повторить отменённое", null, p.text) { step { history.redo(it) } }
    private val typeButton = button(R.drawable.ic_keyboard, "Править текст клавиатурой", p.key, p.text) { if (keysOn) showKeys(false) else touched() }
    private val mic = button(R.drawable.ic_mic, "", p.accent, p.onAccent) { if (dictation == null) record() else pause() }
    private val done = button(R.drawable.ic_check, "Вставить текст", p.accent, p.onAccent, ::finish)

    private var dictation: Dictation? = null
    private var finishing = false
    private var next = Next.STAY
    private var call: Ai.Call? = null
    private var live: LiveRegion? = null
    /** Курсор идёт за диктовкой, пока человек сам его не переставил. */
    private var follow = true
    /** Поле меняем мы, а не человек. */
    private var ours = false
    private var history = History()
    /** Открыты свои буквы. */
    private var keysOn = false

    val text get() = edit.text.toString().trim()

    /** Есть что терять: запись, текст или обработка. */
    val active get() = dictation != null || call != null || text.isNotEmpty()

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(p.bg)
            val r = dp(24).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        isClickable = true // касания не должны проваливаться на клавиатуру под панелью
        setPadding(dp(12), dp(10), dp(12), dp(10))
        topRow = topRow()
        addView(topRow, LayoutParams(-1, dp(44)))
        val body = FrameLayout(context)
        body.addView(edit, FrameLayout.LayoutParams(-1, -1))
        body.addView(list, FrameLayout.LayoutParams(-1, -1))
        addView(body, LayoutParams(-1, 0, 1f).apply { topMargin = dp(6) })
        status.setTextColor(p.dim)
        status.textSize = 14f
        status.maxLines = 3
        status.ellipsize = TextUtils.TruncateAt.END
        status.setPadding(dp(6), dp(2), dp(6), 0)
        status.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        addView(status, LayoutParams(-1, -2))
        keys.visibility = GONE
        addView(keys, LayoutParams(-1, -2).apply { topMargin = dp(6) })
        addView(bottomRow(), LayoutParams(-1, dp(56)).apply { topMargin = dp(8) })
        setUpEditor()
        list.visibility = GONE
        list.isVerticalScrollBarEnabled = false // ложится поверх кнопок; обрезанный ряд и так показывает, что есть ещё
        say(null)
        render()
    }

    private fun dp(v: Int) = context.dp(v)

    private fun topRow() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        medium(style, 15f)
        style.maxLines = 1
        style.ellipsize = TextUtils.TruncateAt.END
        style.gravity = Gravity.CENTER_VERTICAL
        style.setPadding(dp(16), 0, dp(12), 0)
        style.background = context.pill(null, 22)
        style.setOnClickListener { it.tick(); if (call == null) process() else stopProcessing("Обработка отменена") }
        val pill = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = context.pill(p.key, 22)
            clipToOutline = true
            addView(style, LayoutParams(-2, -1, 1f))
            addView(View(context).apply { setBackgroundColor(p.dim); alpha = 0.35f }, LayoutParams(dp(1), dp(22)))
            addView(expand, LayoutParams(dp(46), -1))
        }
        // подпись занимает сколько нужно, но не вытесняет кнопки справа
        addView(FrameLayout(context).apply { addView(pill, FrameLayout.LayoutParams(-2, -1)) }, LayoutParams(0, -1, 1f))
        redoButton.scaleX = -1f // та же стрелка в другую сторону
        addView(LinearLayout(context).apply {
            background = context.pill(p.key, 22)
            clipToOutline = true
            addView(undoButton, LayoutParams(dp(46), -1))
            addView(redoButton, LayoutParams(dp(46), -1))
        }, LayoutParams(-2, -1).apply { leftMargin = dp(8) })
        addView(typeButton, LayoutParams(dp(48), -1).apply { leftMargin = dp(8) })
    }

    private fun bottomRow() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        val drop = button(R.drawable.ic_delete, "Удалить текст и закрыть", p.key, p.text) {
            stopNow()
            actions.close()
        }
        addView(drop, LayoutParams(dp(52), dp(52)))

        medium(resume, 16f)
        resume.gravity = Gravity.CENTER_VERTICAL
        resume.text = "Продолжить"
        resume.setPadding(dp(4), 0, 0, 0)
        resume.setOnClickListener { it.tick(); record() }
        medium(chip, 14f)
        chip.gravity = Gravity.CENTER
        chip.background = context.pill(null, 22)
        chip.setOnClickListener {
            it.tick()
            Prefs.lang = Prefs.lang.next()
            dictation?.changeLang(Prefs.lang)
            render()
        }
        val pill = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = context.pill(p.key, 28)
            setPadding(dp(6), 0, dp(4), 0)
            addView(mic, LayoutParams(dp(44), dp(44)))
            addView(FrameLayout(context).apply {
                addView(level, FrameLayout.LayoutParams(-1, dp(34), Gravity.CENTER_VERTICAL))
                addView(resume, FrameLayout.LayoutParams(-1, -1))
            }, LayoutParams(0, -1, 1f).apply { leftMargin = dp(8) })
            addView(chip, LayoutParams(dp(54), dp(44)))
        }
        addView(pill, LayoutParams(0, -1, 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
        addView(done, LayoutParams(dp(56), dp(56)))
    }

    private fun medium(v: TextView, size: Float) {
        v.setTextColor(p.text)
        v.textSize = size
        v.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun button(icon: Int, label: String, bg: Int?, fg: Int, click: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(fg)
        background = context.pill(bg, 28)
        contentDescription = label
        setOnClickListener { it.tick(); click() }
    }

    // ---- поле ----

    @SuppressLint("ClickableViewAccessibility") // касание только ставит паузу, остальное делает само поле
    private fun setUpEditor() {
        edit.background = null
        edit.gravity = Gravity.TOP
        edit.setTextColor(p.text)
        edit.setHintTextColor(p.dim)
        edit.textSize = Prefs.textSize.toFloat()
        edit.setLineSpacing(0f, 1.12f)
        edit.setPadding(dp(6), dp(4), dp(6), dp(4))
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        edit.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        edit.privateImeOptions = EDITOR
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!ours) edited(start, before, count)
            }
            override fun afterTextChanged(s: Editable?) { if (!ours) render() }
        })
        edit.onSelection = { start, end -> if (!ours) selected(start, end); keys.sync() }
        if (!actions.canType) return setUpOwnTouch()
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var x = 0f; var y = 0f
        edit.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { edit.fromTop = false; x = e.rawX; y = e.rawY }
            if (e.actionMasked == MotionEvent.ACTION_UP && maxOf(abs(e.rawX - x), abs(e.rawY - y)) <= slop) edit.post { touched() }
            false
        }
    }

    /**
     * В окне клавиатуры системное поле само не работает: оно ждёт фокуса окна, которого там не бывает. Поэтому касания
     * разбираем сами: курсор на место касания, двойное или долгое выделяет слово, движение прокручивает.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setUpOwnTouch() {
        edit.showSoftInputOnFocus = false
        fun word(e: MotionEvent) {
            val w = wordAt(edit.text, edit.getOffsetForPosition(e.x, e.y))
            edit.setSelection(w.first, w.last + 1)
            touched()
        }
        val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                edit.fromTop = false
                edit.setSelection(edit.getOffsetForPosition(e.x, e.y))
                touched()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean { word(e); return true }
            override fun onLongPress(e: MotionEvent) { edit.fromTop = false; edit.tick(); word(e) }
            override fun onScroll(from: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean { edit.scrollText(dy.toInt()); return true }
        })
        edit.setOnTouchListener { _, e -> gestures.onTouchEvent(e); true }
    }

    /** Человек взялся за текст: микрофон на паузу, чтобы посторонние звуки не мешали, и клавиатура на экран. */
    private fun touched() {
        pause()
        showList(false)
        edit.requestFocus()
        if (actions.canType) actions.type() else showKeys(true)
    }

    private fun showKeys(on: Boolean) {
        if (keysOn == on) return
        keysOn = on
        keys.visibility = if (on) VISIBLE else GONE
        fit()
    }

    /** Высота панели в окне голосовой клавиатуры. На узком по высоте экране ради букв прячем верхний ряд кнопок. */
    fun fit() {
        val lp = layoutParams ?: return
        if (actions.canType) return // размером управляет служба кнопки
        val low = resources.configuration.screenHeightDp < 600
        keys.rowHeight = dp(if (low) 36 else 48)
        topRow.visibility = if (keysOn && low) GONE else VISIBLE
        lp.height = dp(if (!keysOn) 270 else if (low) 300 else 450)
        requestLayout()
    }

    private fun edited(start: Int, before: Int, count: Int) {
        edit.fromTop = false
        live?.let { if (!it.shift(start, before, count)) live = null }
        if (call != null) stopProcessing("Обработка отменена: текст изменился")
        pause()
    }

    private fun selected(start: Int, end: Int) {
        val r = live ?: return
        if (dictation == null || finishing) return
        if (!r.written) { r.start = minOf(start, end); r.end = maxOf(start, end) } // ещё ничего не сказано: говорим с нового места
        else if (start != r.end || end != r.end) pause()
    }

    /** Записывает [raw] на место текущего куска речи. */
    private fun write(raw: String) {
        val r = live ?: return
        val e = edit.text
        if (raw.isEmpty() && !r.written || r.end > e.length) return
        r.written = true
        edit.fromTop = false
        val t = fitBetween(e.subSequence(0, r.start), raw, e.subSequence(r.end, e.length))
        change {
            difference(e.subSequence(r.start, r.end), t)?.let { d ->
                val tail = r.end - r.start - d.last - 1
                e.replace(r.start + d.first, r.start + d.last + 1, t.substring(d.first, t.length - tail))
            }
            r.end = r.start + t.length
            if (follow) edit.setSelection(r.end)
        }
    }

    /** Курсор в конце, чтобы продолжить диктовку, а показываем с начала, чтобы прочитать. */
    private fun setText(s: String) {
        change {
            edit.setText(s)
            edit.setSelection(edit.length())
        }
        edit.fromTop = true
    }

    private inline fun change(body: () -> Unit) {
        ours = true
        try { body() } finally { ours = false }
        render()
    }

    /** Переходит к другой версии текста: [to] получает нынешний. */
    private fun step(to: (String) -> String) {
        pause()
        live = null
        setText(to(edit.text.toString()))
    }

    /** Показывает клавиатуру для правки; окно панели уже может принимать ввод. */
    fun showKeyboard() {
        edit.requestFocus()
        edit.post { context.getSystemService(InputMethodManager::class.java).showSoftInput(edit, 0) }
    }

    /** До получения фокуса окном система просьбу показать клавиатуру не примет. */
    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has && actions.canType && edit.visibility == VISIBLE) showKeyboard()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) {
            if (list.visibility == VISIBLE) showList(false)
            else {
                val t = text
                stopNow()
                actions.close()
                if (t.isNotEmpty()) context.applicationContext.copyInstead(t, "Текст скопирован")
            }
        }
        return true
    }

    // ---- вид ----

    private fun render() {
        val recording = dictation != null && !finishing
        val busy = finishing || call != null
        style.text = if (call != null) "Обрабатываю…  Отменить" else Styles.current?.label ?: "✨  Обработать"
        val now = edit.text.toString()
        enable(undoButton, !busy && history.canUndo(now))
        enable(redoButton, !busy && history.canRedo(now))
        keys.sync()
        enable(expand, !busy)
        enable(style, !finishing)
        enable(mic, !busy)
        enable(chip, !busy)
        enable(done, !busy)
        mic.setImageResource(if (dictation != null) R.drawable.ic_pause else R.drawable.ic_mic)
        mic.contentDescription = if (dictation != null) "Пауза" else "Продолжить диктовку"
        level.visibility = if (dictation != null) VISIBLE else INVISIBLE
        resume.visibility = if (dictation != null) INVISIBLE else VISIBLE
        enable(resume, !busy)
        chip.text = Prefs.lang.chip
        chip.contentDescription = "Язык: ${Prefs.lang.title}. Нажмите, чтобы сменить"
        edit.hint = if (recording) "Говорите…" else "Нажмите на микрофон и говорите"
        edit.alpha = if (call != null) 0.5f else 1f
        keepScreenOn = dictation != null || call != null
    }

    private fun enable(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.4f
    }

    private fun say(message: String?) {
        status.text = message
        status.visibility = if (message.isNullOrEmpty()) GONE else VISIBLE
    }

    private fun showList(on: Boolean) {
        if (on) { pause(); fillList() }
        list.visibility = if (on) VISIBLE else GONE
        edit.visibility = if (on) INVISIBLE else VISIBLE
        keys.visibility = if (keysOn && !on) VISIBLE else GONE
        expand.rotation = if (on) 180f else 0f
        if (!on && edit.isFocusable) edit.requestFocus()
    }

    private fun fillList() {
        val col = LinearLayout(context).apply { orientation = VERTICAL }
        val items = Styles.all.map { s -> Pair(s.label) { Styles.current = s; showList(false); process() } } +
            Pair("⚙️  Настроить") { actions.settings() }
        for ((i, pair) in items.chunked(2).withIndex()) {
            val row = LinearLayout(context)
            for ((j, item) in pair.withIndex()) {
                val v = TextView(context)
                medium(v, 15f)
                v.text = item.first
                v.maxLines = 1
                v.ellipsize = TextUtils.TruncateAt.END
                v.gravity = Gravity.CENTER_VERTICAL
                v.setPadding(dp(14), 0, dp(10), 0)
                v.background = context.pill(p.card, 16)
                v.setOnClickListener { it.tick(); item.second() }
                row.addView(v, LayoutParams(0, dp(48), 1f).apply { if (j > 0) leftMargin = dp(8) })
            }
            if (pair.size == 1) row.addView(View(context), LayoutParams(0, 1, 1f).apply { leftMargin = dp(8) })
            col.addView(row, LayoutParams(-1, -2).apply { if (i > 0) topMargin = dp(8) })
        }
        list.removeAllViews()
        list.addView(col)
    }

    // ---- запись ----

    /** Панель открыли: сразу слушаем. Если остался текст с прошлого раза, показываем его. */
    fun start() {
        showKeys(false)
        stopNow()
        edit.textSize = Prefs.textSize.toFloat()
        val saved = draft
        draft = null
        if (saved == null) return record()
        history = saved.second
        setText(saved.first)
    }

    private fun record() {
        if (dictation != null || call != null) return
        showList(false)
        if (!Dictation.canRecord(context)) return say("Нет доступа к микрофону. Откройте UpVoice и разрешите его.")
        say(null)
        BaseInputConnection.removeComposingSpans(edit.text) // клавиатура могла не дописать слово
        if (edit.hasWindowFocus()) context.getSystemService(InputMethodManager::class.java).restartInput(edit)
        level.clear()
        if (edit.fromTop) { edit.fromTop = false; edit.bringPointIntoView(edit.selectionEnd) }
        follow = true
        next = Next.STAY
        live = LiveRegion(minOf(edit.selectionStart, edit.selectionEnd), maxOf(edit.selectionStart, edit.selectionEnd))
        dictation = Dictation(Prefs.lang, this).also { it.start() }
        render()
    }

    private fun pause() {
        if (dictation == null) return
        follow = false
        dictation?.stop()
    }

    /** Закончить и вставить, что получилось. */
    fun finish() {
        call?.cancel()
        call = null
        if (dictation == null) return insertNow()
        if (next != Next.PARK) next = Next.INSERT
        dictation?.stop()
    }

    private fun insertNow() {
        val t = text
        stopNow()
        actions.insert(t)
    }

    /** Бросить всё без вставки. */
    fun stopNow() {
        next = Next.STAY
        dictation?.cancel()
        call?.cancel()
        call = null
        history = History()
        idle()
        showList(false)
        say(null)
        setText("")
    }

    /** Закрыть панель, но показать этот же текст, когда её откроют снова. */
    fun park() {
        if (dictation == null) return parkNow()
        next = Next.PARK
        dictation?.stop()
    }

    private fun parkNow() {
        val t = text
        val h = history
        stopNow()
        draft = if (t.isEmpty()) null else t to h
        actions.close()
    }

    private fun idle() {
        dictation = null
        finishing = false
        live = null
        level.clear()
    }

    override fun onText(text: String) = write(text)

    override fun onLevel(level: Float) = this.level.push(level)

    override fun onQuiet() {
        if (Prefs.autoStop && !hasWindowFocus() && !keysOn) finish()
    }

    override fun onFinishing() {
        finishing = true
        level.clear()
        render()
    }

    override fun onDone(text: String) {
        write(text)
        val then = next
        next = Next.STAY
        idle()
        render()
        when (then) {
            Next.STAY -> Unit
            Next.INSERT -> insertNow()
            Next.PROCESS -> process()
            Next.PARK -> parkNow()
        }
    }

    override fun onError(message: String) {
        val then = next
        next = Next.STAY
        idle()
        if (then == Next.PARK) return parkNow()
        if (then == Next.INSERT && text.isNotEmpty()) return insertNow()
        say(message)
        render()
    }

    // ---- ИИ ----

    private fun process() {
        if (dictation != null) {
            next = Next.PROCESS
            dictation?.stop()
            return
        }
        showList(false)
        val cfg = Prefs.aiConfig
        val s = Styles.current
        if (!cfg.ready || s == null) {
            say(if (s == null) "Добавьте вариант обработки в UpVoice." else "Сначала подключите ИИ: откройте UpVoice, раздел «ИИ».")
            return actions.settings()
        }
        val shown = edit.text.toString()
        if (shown.isBlank()) return say("Сначала скажите или напишите текст.")
        say(null)
        call = Ai.process(cfg, s, history.source(shown, s.chain)) { result ->
            call = null
            result.onSuccess { history.processed(shown, it, s.chain); setText(it) }.onFailure { say(it.message) }
            render()
        }
        render()
    }

    private fun stopProcessing(why: String) {
        call?.cancel()
        call = null
        say(why)
        render()
    }

    companion object {
        /** По этой метке служба отличает поле панели от поля приложения. */
        const val EDITOR = "app.upvoice.panel"
        private var draft: Pair<String, History>? = null
    }
}

/** Поле, которое сообщает о переносе курсора и умеет показывать начало текста, пока курсор стоит в конце. */
class Editor(c: Context) : EditText(c, null, 0, R.style.PanelEditor) {
    var onSelection: ((Int, Int) -> Unit)? = null
    var fromTop = false

    /** Здесь система прокручивает поле к курсору. */
    override fun onPreDraw(): Boolean {
        val draw = super.onPreDraw()
        if (fromTop) scrollTo(0, 0)
        return draw
    }

    fun scrollText(by: Int) {
        fromTop = false
        val max = (layout?.height ?: return) + totalPaddingTop + totalPaddingBottom - height
        scrollTo(0, (scrollY + by).coerceIn(0, maxOf(0, max)))
    }

    override fun onSelectionChanged(start: Int, end: Int) {
        super.onSelectionChanged(start, end)
        onSelection?.invoke(start, end)
    }
}

fun isPasswordType(type: Int): Boolean {
    val v = type and InputType.TYPE_MASK_VARIATION
    return when (type and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> v == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> v == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

fun Context.copy(text: String) = getSystemService(ClipboardManager::class.java)
    .setPrimaryClip(ClipData.newPlainText("UpVoice", text))

/** Вставить некуда (поле закрылось или сменилось): текст не теряется, а остаётся в буфере обмена. */
fun Context.copyInstead(text: String, why: String = "Открыто другое поле ввода. Текст скопирован, его можно вставить вручную") {
    copy(text)
    Toast.makeText(this, why, Toast.LENGTH_LONG).show()
}
