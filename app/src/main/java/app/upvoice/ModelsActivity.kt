package app.upvoice

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/** Выбор модели из списка сервиса; если списка нет, название можно вписать руками. */
class ModelsActivity : Screen() {
    private var all = emptyList<AiModel>()
    private var shown = emptyList<AiModel>()
    private var query = ""
    private var call: Ai.Call? = null
    private lateinit var status: TextView

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val row = old as? LinearLayout ?: column().apply {
                setPadding(dp(20), dp(12), dp(20), dp(12))
                minimumHeight = dp(56)
                addView(label("", 16f, p.text))
                addView(label("", 13f, p.dim))
            }
            val m = shown[i]
            val name = row.getChildAt(0) as TextView
            name.text = m.id
            name.setTextColor(if (m.id == Prefs.ai("model")) p.accent else p.text)
            val about = row.getChildAt(1) as TextView
            about.text = m.about
            about.visibility = if (m.about.isEmpty()) View.GONE else View.VISIBLE
            return row
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val col = column()
        val head = column().apply { setPadding(dp(20), dp(12), dp(20), dp(8)) }
        head.addView(header("Модель"))
        head.addView(field("", "Поиск или название модели") { query = it.trim(); filter() }, top(8))
        status = label("Загружаю список…", 14f, p.dim)
        head.addView(status, top(8))
        col.addView(head)
        val list = ListView(this).apply {
            divider = null
            clipToPadding = false
            adapter = this@ModelsActivity.adapter
            setOnItemClickListener { _, _, i, _ -> choose(shown[i]) }
        }
        col.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        show(col)
        call = Ai.models(Prefs.aiConfig) { r ->
            call = null
            r.onSuccess { all = it; status.text = "Моделей: ${it.size}" }
                .onFailure { status.text = "${it.message}\nНазвание модели можно вписать в поле выше." }
            filter()
        }
    }

    override fun onDestroy() {
        call?.cancel()
        super.onDestroy()
    }

    private fun filter() {
        val words = query.lowercase().split(' ').filter { it.isNotEmpty() }
        val found = all.filter { m -> words.all { it in m.id.lowercase() } }
        val own = query.isNotEmpty() && all.none { it.id == query }
        shown = if (own) found + AiModel(query, "Использовать это название", null) else found
        adapter.notifyDataSetChanged()
    }

    private fun choose(m: AiModel) {
        Prefs.ai("model", m.id)
        Prefs.ai("efforts", m.efforts)
        finish()
    }
}
