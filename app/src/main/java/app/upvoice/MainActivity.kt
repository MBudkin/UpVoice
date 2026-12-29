package app.upvoice

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Включение по шагам, проверка и настройки. */
class MainActivity : Screen() {
    private lateinit var ai: TextView
    private lateinit var steps: LinearLayout
    private lateinit var update: LinearLayout
    private lateinit var updateHere: LinearLayout
    private lateinit var version: TextView
    private val updates: () -> Unit = ::showUpdate
    private lateinit var langs: LinearLayout
    private lateinit var sizes: LinearLayout
    private lateinit var sample: TextView
    private lateinit var model: TextView
    private lateinit var modelButton: TextView
    private var askedMic = false
    private var remote: ModelStore.Remote? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val col = page()
        col.addView(label("UpVoice", 32f, p.text, bold = true))
        col.addView(label("Голосовой ввод рядом с вашей клавиатурой. Речь распознаётся на телефоне, без интернета.", 16f, p.dim), top(4))

        update = card()
        col.addView(update, top(20))
        steps = column()
        col.addView(steps, top(20))

        col.addView(title("Попробуйте"), top(28))
        col.addView(field("", "Нажмите сюда, затем на микрофон у клавиатуры", PROMPT) {}.apply { minLines = 3; gravity = Gravity.TOP }, top(10))
        col.addView(label("Коснитесь текста в панели, чтобы поправить его: запись встанет на паузу. Кнопка микрофона продолжит с места курсора.", 14f, p.dim), top(8))

        col.addView(title("Файлы в текст"), top(28))
        col.addView(label("Диктофон, голосовые сообщения, видео. Можно и прямо из мессенджера: «Поделиться», затем «Расшифровать в UpVoice».", 15f, p.dim), top(6))
        col.addView(action("Открыть", { startActivity(Intent(this, FilesActivity::class.java)) }), top(10).apply { width = -2 })

        col.addView(title("ИИ"), top(28))
        ai = label("", 15f, p.dim)
        col.addView(ai, top(6))
        col.addView(action("Настроить", { startActivity(Intent(this, AiActivity::class.java)) }), top(10).apply { width = -2 })

        col.addView(title("Язык распознавания"), top(28))
        langs = LinearLayout(this)
        col.addView(langs, top(10))
        col.addView(label("Язык можно менять и во время записи: уже сказанное распознается заново.", 14f, p.dim), top(8))

        col.addView(title("Диктовка"), top(28))
        col.addView(toggle("Вставлять текст автоматически, когда я замолчу", Prefs.autoStop) { Prefs.autoStop = it }, top(6))
        col.addView(toggle("Открывать клавиатуру после вставки текста", Prefs.keyboardAfter) { Prefs.keyboardAfter = it }, top(4))
        col.addView(label("Если выключить, клавиатура появится, только когда вы сами коснётесь поля ввода.", 14f, p.dim), top(4))
        col.addView(label("Размер текста в панели", 16f, p.text), top(16))
        sizes = LinearLayout(this)
        col.addView(sizes, top(8))
        sample = label("Так будет выглядеть надиктованный текст.", 17f, p.text)
        col.addView(sample, top(10))

        col.addView(title("Приложение"), top(28))
        version = label("", 15f, p.dim)
        col.addView(version, top(6))
        updateHere = card()
        col.addView(updateHere, top(10))
        col.addView(action("Проверить обновление", { Updater.check(quiet = false) }, quiet = true), top(10).apply { width = -2 })
        col.addView(toggle("Проверять обновления автоматически", Updater.auto) { Updater.auto = it }, top(8))

        col.addView(title("Модель распознавания"), top(28))
        model = label("", 15f, p.dim)
        col.addView(model, top(6))
        modelButton = action("Проверить обновление модели", ::updateModel)
        col.addView(modelButton, top(10))
        col.addView(label("Распознавание: tinyasr, лицензия GPL-3.0. Интернет нужен только для обновлений и для обработки текста через ИИ, если вы его подключили. Записи голоса не покидают телефон.", 14f, p.dim), top(16))

        val page = scroll(col) as ScrollView
        // карточка обновления наверху появляется и растёт: то, что сейчас на экране, не должно от этого прыгать
        steps.addOnLayoutChangeListener { _, _, y, _, _, _, old, _, _ -> if (page.scrollY > old) page.scrollBy(0, y - old) }
        show(page)
        showModel("Языки: русский и английский")
    }

    override fun onResume() {
        super.onResume()
        showSteps()
        showLangs()
        showSizes()
        val c = Prefs.aiConfig
        ai.text = if (c.ready) "${c.provider.title}, ${c.model}" else "Исправит ошибки и перепишет текст в нужном стиле. Нужен ключ OpenRouter или OpenAI."
        Updater.listeners += updates
        showUpdate()
        Updater.check(quiet = true)
        Engine.warmUp()
    }

    override fun onPause() {
        Updater.listeners -= updates
        super.onPause()
    }

    // ---- обновление ----

    /** Карточка есть и наверху, чтобы её заметили, и рядом с кнопкой проверки, чтобы ответ был там, где нажали. */
    private fun showUpdate() {
        val r = Updater.found
        // всегда две строки: иначе на время проверки всё ниже дёргалось бы
        version.text = "Версия ${BuildConfig.VERSION_NAME}\n" + (Updater.status ?: if (r != null) "Есть обновление" else "Новые версии появятся здесь")
        fillUpdate(update, r, Updater.status)
        fillUpdate(updateHere, r, null)
        if (r != null && !Updater.working) Updater.askConfirm(this, auto = true)
    }

    private fun fillUpdate(card: LinearLayout, r: Release?, status: String?) {
        card.visibility = if (r == null) View.GONE else View.VISIBLE
        if (r == null) return
        card.removeAllViews()
        card.addView(label("Доступна версия ${r.version}", 18f, p.accent, bold = true))
        if (r.notes.isNotEmpty()) card.addView(label(r.notes, 15f, p.text), top(6))
        if (status != null) card.addView(label(status, 15f, p.dim), top(10))
        val part = Updater.progress
        if (part != null) card.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            progressTintList = ColorStateList.valueOf(p.accent)
            progress = (part * 100).toInt()
        }, top(6))
        if (Updater.working) return
        if (Updater.confirm != null) {
            card.addView(action("Установить", { Updater.askConfirm(this, auto = false) }), top(12).apply { width = -2 })
            return
        }
        val may = mayInstall()
        if (!may) card.addView(label("Сначала Android попросит разрешить UpVoice устанавливать приложения. Это нужно один раз.", 14f, p.dim), top(10))
        card.addView(action(if (may) "Обновить (${r.size / 1_000_000} МБ)" else "Разрешить", {
            if (mayInstall()) Updater.install(applicationContext, r)
            else startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", packageName, null)))
        }), top(12).apply { width = -2 })
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, names, results)
        showSteps()
    }

    // ---- шаги ----

    private fun showSteps() {
        steps.removeAllViews()
        val mic = Dictation.canRecord(this)
        val bubble = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .split(':').any { ComponentName.unflattenFromString(it) == ComponentName(this, BubbleService::class.java) }
        val ime = getSystemService(InputMethodManager::class.java).enabledInputMethodList.any { it.packageName == packageName }
        if ((bubble || ime) && Build.VERSION.SDK_INT >= 33 && !Prefs.sp.getBoolean("asked_notes", false)) {
            Prefs.sp.edit().putBoolean("asked_notes", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2) // сообщать о новых версиях
        }

        step("Микрофон", "Чтобы слышать вас во время диктовки.", mic, "Разрешить") {
            if (askedMic && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) openAppInfo()
            else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            askedMic = true
        }
        step(
            "Кнопка у клавиатуры",
            "Микрофон появится рядом с клавиатурой, переключать её не придётся. В открывшемся списке выберите «UpVoice: кнопка у клавиатуры»." +
                if (Build.VERSION.SDK_INT >= 33 && !bubble) "\n\nЕсли Android не даёт включить: откройте «О приложении», " +
                    "нажмите ⋮ вверху справа и выберите «Разрешить ограниченные настройки»." else "",
            bubble, "Включить", if (Build.VERSION.SDK_INT >= 33) ::openAppInfo else null,
        ) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        step(
            "Запасной вариант: голосовая клавиатура",
            "Подойдёт, если вы не хотите давать доступ к специальным возможностям. Открывается кнопкой смены клавиатуры, " +
                "а после вставки текста сама возвращает обычную клавиатуру.",
            ime, "Включить",
        ) { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
    }

    private fun openAppInfo() =
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    private fun step(name: String, about: String, ok: Boolean, button: String, info: (() -> Unit)? = null, click: () -> Unit) {
        val card = card()
        card.addView(label(if (ok) "✓  $name" else name, 18f, if (ok) p.accent else p.text, bold = true))
        card.addView(label(about, 15f, p.dim), top(4))
        if (!ok) {
            val row = LinearLayout(this)
            row.addView(action(button, click))
            if (info != null) row.addView(action("О приложении", info, quiet = true), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
            card.addView(row, top(12))
        }
        steps.addView(card, top(if (steps.childCount == 0) 0 else 10))
    }

    // ---- язык ----

    private fun showLangs() {
        langs.removeAllViews()
        for (l in Lang.entries) {
            val v = choice(l.title, l == Prefs.lang) { Prefs.lang = l; showLangs() }
            langs.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (l.ordinal > 0) leftMargin = dp(8) })
        }
    }

    private fun showSizes() {
        sizes.removeAllViews()
        for ((name, size) in listOf("Мелкий" to 15, "Средний" to 17, "Крупный" to 20)) {
            val v = choice(name, size == Prefs.textSize) { Prefs.textSize = size; showSizes() }
            sizes.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (sizes.childCount > 0) leftMargin = dp(8) })
        }
        sample.textSize = Prefs.textSize.toFloat()
    }

    // ---- модель ----

    private fun showModel(status: String) {
        model.text = "$status\nВерсия ${ModelStore.currentSha.take(7)}"
    }

    private fun updateModel() {
        if (!updating.compareAndSet(false, true)) return showModel("Модель уже обновляется")
        modelButton.isEnabled = false
        val r = remote
        showModel(if (r == null) "Проверяю…" else "Скачиваю…")
        thread {
            try {
                if (r == null) {
                    val found = ModelStore.check()
                    updating.set(false)
                    ui {
                        remote = found
                        modelButton.text = if (found == null) "Проверить обновление модели" else "Скачать (${found.size / 1_000_000} МБ)"
                        ready(if (found == null) "Установлена последняя версия" else "Доступна новая версия модели")
                    }
                } else {
                    var shown = -1
                    val file = ModelStore.download(r) { f ->
                        val percent = (f * 100).toInt()
                        if (percent != shown) { shown = percent; ui { showModel("Скачиваю… $percent%") } }
                    }
                    Engine.install(file, r.sha) { error ->
                        updating.set(false)
                        ui {
                            if (error == null) { remote = null; modelButton.text = "Проверить обновление модели" }
                            ready(if (error == null) "Модель обновлена" else "Новая модель не подошла, осталась прежняя: $error")
                        }
                    }
                }
            } catch (e: Exception) {
                updating.set(false)
                ui { ready("Не удалось обновить модель: ${problem(e)}") }
            }
        }
    }

    private fun ready(status: String) {
        showModel(status)
        modelButton.isEnabled = true
    }

    private fun ui(f: () -> Unit) = runOnUiThread { if (!isDestroyed) f() }

    private companion object {
        /** Одно обновление на всё приложение, даже если экран пересоздали. */
        val updating = AtomicBoolean()
    }
}
