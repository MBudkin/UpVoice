package app.upvoice

import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import java.util.UUID

/** Один вариант обработки: значок, название и задание для модели. */
class StyleActivity : Screen() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val old = Styles.all.firstOrNull { it.id == intent.getStringExtra("id") }
        val col = page()
        col.addView(header(if (old == null) "Свой вариант" else "Вариант обработки"))

        val row = LinearLayout(this)
        // id нужны, чтобы система сохранила несохранённое при повороте экрана
        val emoji = field(old?.emoji ?: "🪄", "🪄") {}.apply { gravity = Gravity.CENTER; contentDescription = "Значок"; id = android.R.id.icon }
        val name = field(old?.name.orEmpty(), "Например, «Для отзыва»", PROMPT) {}.apply { maxLines = 1; id = android.R.id.title }
        row.addView(emoji, LinearLayout.LayoutParams(dp(64), -2))
        row.addView(name, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
        col.addView(label("Значок и название", 14f, p.dim), top(16))
        col.addView(row, top(6))

        col.addView(label("Что сделать с текстом", 14f, p.dim), top(16))
        val prompt = field(old?.prompt.orEmpty(), "Например: перепиши как короткий отзыв о товаре, без восклицаний", PROMPT) {}
            .apply { minLines = 6; gravity = Gravity.TOP; id = android.R.id.text1 }
        col.addView(prompt, top(6))
        col.addView(label("Не нужно просить «верни только текст» и «исправь ошибки распознавания»: это модель уже знает.", 14f, p.dim), top(8))

        val chain = toggle("Брать уже обработанный текст", old?.chain == true) {}.apply { id = android.R.id.checkbox }
        col.addView(chain, top(16))
        col.addView(label("Включите для перевода: сначала выберите стиль, затем перевод, и переведётся готовый текст. " +
            "Если выключено, вариант каждый раз берёт исходный текст.", 14f, p.dim), top(4))

        val buttons = FlowLayout(this)
        buttons.addView(action("Сохранить", {
            val n = name.text.toString().trim()
            val t = prompt.text.toString().trim()
            if (n.isEmpty()) name.error = "Нужно название"
            else if (t.isEmpty()) prompt.error = "Напишите задание"
            else {
                Styles.save(Style(old?.id ?: UUID.randomUUID().toString(), emoji.text.toString().trim().ifEmpty { "🪄" }, n, t, chain.isChecked))
                finish()
            }
        }))
        if (old != null) buttons.addView(action("Удалить", {
            AlertDialog.Builder(this).setMessage("Удалить «${old.name}»?")
                .setPositiveButton("Удалить") { _, _ -> Styles.delete(old.id); finish() }
                .setNegativeButton("Отмена", null).show()
        }, quiet = true))
        col.addView(buttons, top(20))
        show(scroll(col))
    }
}
