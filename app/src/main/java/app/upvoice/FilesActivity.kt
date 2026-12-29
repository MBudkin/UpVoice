package app.upvoice

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** Расшифровка готовых записей. Сюда же приходят файлы из «Поделиться» в других приложениях. */
class FilesActivity : Screen() {
    private lateinit var langs: LinearLayout
    private lateinit var error: TextView
    private lateinit var work: LinearLayout
    private lateinit var name: TextView
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView
    private lateinit var live: TextView
    private lateinit var records: LinearLayout
    private var wasBusy = false
    private val update: () -> Unit = ::refresh

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val col = page()
        col.addView(header("Файлы в текст"))
        col.addView(label("Аудио или видео с телефона либо через «Поделиться» из мессенджера и диктофона. Всё распознаётся на телефоне, из видео берётся только звук.", 15f, p.dim), top(4))
        col.addView(label("Язык записи", 14f, p.dim), top(20))
        langs = LinearLayout(this)
        col.addView(langs, top(6))
        col.addView(action("Выбрать файлы", ::pick), top(16))
        error = label("", 15f, p.warn)
        col.addView(error, top(12))

        name = label("", 16f, p.text, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { progressTintList = ColorStateList.valueOf(p.accent) }
        status = label("", 14f, p.dim)
        live = label("", 16f, p.text)
        work = card().apply {
            addView(name)
            addView(bar, top(10))
            addView(status, top(4))
            addView(live, top(10))
            addView(action("Остановить", { Files.cancel() }, quiet = true), top(12).apply { width = -2 })
        }
        col.addView(work, top(16))
        records = column()
        col.addView(records, top(24))
        show(scroll(col))
        if (state == null) take(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        Files.listeners += update
        showLangs()
        showRecords()
        refresh()
    }

    override fun onPause() {
        visible = false
        Files.listeners -= update
        super.onPause()
    }

    // ---- откуда берутся файлы ----

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*", "application/ogg", "application/octet-stream"))
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(i, PICK)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == PICK && result == RESULT_OK && data != null) add(clips(data).ifEmpty { listOfNotNull(data.data) })
    }

    private fun clips(i: Intent) = i.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty()

    @Suppress("DEPRECATION")
    private fun take(i: Intent) {
        if (i.action != Intent.ACTION_SEND && i.action != Intent.ACTION_SEND_MULTIPLE) return
        // после поворота или возврата из списка недавних тот же файл не начинаем снова
        if (i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val list = runCatching { // прислать сюда могут что угодно
            when (val x = i.extras?.get(Intent.EXTRA_STREAM)) {
                is Uri -> listOf(x)
                is List<*> -> x.filterIsInstance<Uri>()
                else -> emptyList()
            }.ifEmpty { clips(i) }
        }.getOrDefault(emptyList())
        add(list)
    }

    private fun add(list: List<Uri>) {
        if (list.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 33 && !Prefs.sp.getBoolean("asked_notes", false)) {
            Prefs.sp.edit().putBoolean("asked_notes", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0) // чтобы был виден ход работы в фоне
        }
        Files.fresh = null
        Files.add(this, list)
    }

    // ---- вид ----

    private fun showLangs() {
        langs.removeAllViews()
        for (l in Lang.entries) langs.addView(
            choice(l.title, l == Prefs.lang) { Files.changeLang(l); showLangs() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { if (l.ordinal > 0) leftMargin = dp(8) },
        )
    }

    private fun refresh() {
        error.text = Files.error
        error.visibility = if (Files.error == null) View.GONE else View.VISIBLE
        work.visibility = if (Files.busy) View.VISIBLE else View.GONE
        val job = Files.job
        name.text = Files.item?.name ?: "Открываю файл…"
        val part = job?.progress
        bar.isIndeterminate = part == null || part == 0f
        bar.progress = ((part ?: 0f) * 100).toInt()
        status.text = listOfNotNull(
            part?.let { "${(it * 100).toInt()}%" }, job?.let { "распознано ${DateUtils.formatElapsedTime(it.seconds.toLong())}" },
            Files.waiting.takeIf { it > 0 }?.let { "в очереди ещё $it" },
        ).joinToString(", ")
        val text = job?.text.orEmpty()
        live.text = if (text.length > TAIL) "…" + text.takeLast(TAIL) else text
        live.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        if (wasBusy != Files.busy || records.tag != Files.item?.id) showRecords()
        wasBusy = Files.busy
        val ready = Files.fresh
        if (ready != null && !Files.busy) {
            Files.fresh = null
            if (Files.error == null) open(ready) // иначе остаёмся здесь, чтобы было видно, что не получилось
        }
    }

    private fun open(id: Long) = startActivity(Intent(this, RecordActivity::class.java).putExtra("id", id))

    private fun showRecords() {
        records.removeAllViews()
        records.tag = Files.item?.id
        val all = Records.all().filter { it.id != Files.item?.id }
        if (all.isNotEmpty()) records.addView(title("Готовые расшифровки"))
        for (r in all) records.addView(card().apply {
            addView(label(r.name, 16f, p.text, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
            val date = DateUtils.formatDateTime(context, r.id, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
            addView(label(if (r.done) date else "$date, расшифрована только часть", 13f, p.dim), top(2))
            addView(label(r.text.take(200).replace('\n', ' '), 14f, p.dim).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, top(6))
            setOnClickListener { open(r.id) }
        }, top(10))
    }

    companion object {
        private const val PICK = 1
        private const val TAIL = 500

        /** Экран открыт: отдельное уведомление о готовности не нужно. */
        var visible = false
            private set
    }
}
