package app.upvoice

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.widget.EditText
import android.widget.Toast
import kotlin.concurrent.thread

/** Готовая расшифровка: прочитать, поправить, скопировать, отправить или сохранить в файл. */
class RecordActivity : Screen() {
    private var record: Record? = null
    private lateinit var edit: EditText

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val r = Records.get(intent.getLongExtra("id", 0)) ?: return finish()
        record = r
        val col = page()
        col.addView(header("Расшифровка"))
        col.addView(label(r.name, 15f, p.dim).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE }, top(4))
        if (!r.done) col.addView(label("Расшифрована только часть записи.", 15f, p.warn), top(4))
        val buttons = FlowLayout(this)
        buttons.addView(action("Копировать", { long { copy(text()); toast("Скопировано") } }))
        buttons.addView(action("Отправить", {
            long { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text()), null)) }
        }, quiet = true))
        buttons.addView(action("Сохранить в .txt", {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, r.name.substringBeforeLast('.') + ".txt"), SAVE)
        }, quiet = true))
        buttons.addView(action("Удалить", {
            AlertDialog.Builder(this).setMessage("Удалить расшифровку «${r.name}»?")
                .setPositiveButton("Удалить") { _, _ -> record = null; Records.delete(r.id); finish() }
                .setNegativeButton("Отмена", null).show()
        }, quiet = true))
        col.addView(buttons, top(14))
        edit = field(r.text, "", PROMPT) {}.apply { gravity = Gravity.TOP; textSize = 17f; setLineSpacing(0f, 1.15f); id = android.R.id.text1; isSaveEnabled = false } // длинный текст не влезет в состояние экрана, он сохраняется в onPause
        col.addView(edit, top(16))
        show(scroll(col))
    }

    private fun text() = edit.text.toString()

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    /** Расшифровка на много часов не помещается в буфер обмена. */
    private fun long(send: () -> Unit) = try { send() } catch (_: RuntimeException) { toast("Текст слишком длинный, сохраните его в файл") }

    override fun onPause() {
        super.onPause()
        val r = record ?: return
        if (text() == r.text) return
        val new = Record(r.id, r.name, text(), r.done)
        if (Records.save(new)) record = new else toast("Не удалось сохранить изменения, проверьте свободное место")
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val to = data?.data
        if (code != SAVE || result != RESULT_OK || to == null) return
        val bytes = text().toByteArray()
        thread {
            val ok = runCatching { contentResolver.openOutputStream(to, "wt")!!.use { it.write(bytes) } }.isSuccess
            runOnUiThread { toast(if (ok) "Сохранено" else "Не удалось сохранить файл") }
        }
    }

    private companion object { const val SAVE = 1 }
}
