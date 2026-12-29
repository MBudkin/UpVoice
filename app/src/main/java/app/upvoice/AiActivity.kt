package app.upvoice

import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Настройки ИИ: сервис, адрес, ключ, модель, размышление и варианты обработки. */
class AiActivity : Screen() {
    private lateinit var service: LinearLayout
    private lateinit var styles: LinearLayout
    private var test: Ai.Call? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val col = page()
        col.addView(header("ИИ"))
        col.addView(label("Исправляет и переписывает надиктованный текст. Он отправляется на выбранный адрес, только когда вы сами нажимаете кнопку обработки.", 15f, p.dim), top(4))
        service = column()
        col.addView(service, top(20))
        col.addView(title("Варианты обработки"), top(32))
        col.addView(label("Нажмите, чтобы изменить название или задание. Стандартные тоже можно менять.\n\nВыбираете разные стили подряд: каждый берёт исходный текст. " +
            "Выбираете стиль, а потом перевод: переводится уже обработанный текст.", 14f, p.dim), top(4))
        styles = column()
        col.addView(styles, top(12))
        show(scroll(col))
    }

    override fun onResume() {
        super.onResume()
        BubbleService.current?.park()
        showService()
        showStyles()
    }

    override fun onPause() {
        super.onPause()
        test?.cancel()
        test = null
    }

    private fun showService() {
        test?.cancel()
        test = null
        service.removeAllViews()
        val now = Prefs.provider
        val row = LinearLayout(this)
        for (x in Provider.entries) row.addView(
            choice(x.title, x == now) { Prefs.provider = x; showService() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { if (x.ordinal > 0) leftMargin = dp(8) },
        )
        service.addView(row)

        service.addView(label("Адрес", 14f, p.dim), top(16))
        val plain = label("Адрес без https: ключ и текст пойдут по сети без шифрования.", 14f, p.warn)
        fun check(url: String) { plain.visibility = if (url.startsWith("http://")) View.VISIBLE else View.GONE }
        service.addView(field(Prefs.ai("url").orEmpty(), now.url, ADDRESS) { val u = Ai.normalizeUrl(it); Prefs.ai("url", u); check(u) }, top(6))
        service.addView(plain, top(6))
        check(Prefs.ai("url").orEmpty())
        service.addView(label("Оставьте пустым, чтобы подключаться к ${now.title} напрямую. Если у вас свой прокси, впишите его адрес.", 14f, p.dim), top(6))

        service.addView(label("Ключ API", 14f, p.dim), top(16))
        service.addView(field(Prefs.ai("key").orEmpty(), if (now == Provider.OPENROUTER) "sk-or-…" else "sk-…", SECRET) {
            Prefs.ai("key", it.filterNot(Char::isWhitespace))
        }, top(6))
        service.addView(label("Хранится только на этом телефоне.", 14f, p.dim), top(6))

        service.addView(label("Модель", 14f, p.dim), top(16))
        val model = Prefs.ai("model").orEmpty()
        service.addView(card().apply {
            addView(label(model.ifEmpty { "Выбрать модель" }, 16f, if (model.isEmpty()) p.accent else p.text, bold = true))
            setOnClickListener { startActivity(Intent(context, ModelsActivity::class.java)) }
        }, top(6))

        val levels = Effort.options(Prefs.ai("efforts"))
        if (levels.size > 1) {
            service.addView(label("Уровень размышления", 14f, p.dim), top(16))
            val flow = FlowLayout(this)
            fun fill() {
                flow.removeAllViews()
                for (e in levels) flow.addView(choice(e.title, e == Prefs.aiConfig.effort) { Prefs.ai("effort", e.name); fill() })
            }
            fill()
            service.addView(flow, top(6))
            service.addView(label("Чем выше уровень, тем дольше ответ и дороже запрос. Для правки текста хватает низкого.", 14f, p.dim), top(6))
        }

        val result = label("", 15f, p.dim).apply { visibility = View.GONE }
        service.addView(action("Проверить подключение", { check(result) }), top(20).apply { width = -2 })
        service.addView(result, top(10))
    }

    private fun check(result: TextView) {
        test?.cancel()
        test = null
        result.visibility = View.VISIBLE
        val cfg = Prefs.aiConfig
        if (!cfg.ready) {
            result.text = if (cfg.model.isEmpty()) "Сначала выберите модель." else "Сначала впишите ключ."
            return
        }
        result.text = "Жду ответа…"
        val from = System.nanoTime()
        test = Ai.process(cfg, Styles.standard[0], "ну привет эта праверка связи") { r ->
            test = null
            val s = (System.nanoTime() - from) / 1_000_000 / 1000.0
            result.text = r.fold({ "Подключение работает, ответ за ${"%.1f".format(s)} с: $it" }, { it.message })
        }
    }

    private fun showStyles() {
        styles.removeAllViews()
        for (s in Styles.all) {
            val c = card()
            c.addView(label(s.label, 17f, p.text, bold = true))
            c.addView(label(s.prompt, 14f, p.dim).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, top(4))
            c.setOnClickListener { startActivity(Intent(this, StyleActivity::class.java).putExtra("id", s.id)) }
            styles.addView(c, top(if (styles.childCount == 0) 0 else 10))
        }
        val row = FlowLayout(this)
        row.addView(action("Добавить свой вариант", { startActivity(Intent(this, StyleActivity::class.java)) }))
        val changed = Styles.standard.any { s -> Styles.all.none { it.id == s.id && it.label == s.label && it.prompt == s.prompt && it.chain == s.chain } }
        if (changed) row.addView(action("Вернуть стандартные", { Styles.restore(); showStyles() }, quiet = true))
        styles.addView(row, top(12))
    }
}
