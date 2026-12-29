package app.upvoice

import org.json.JSONArray
import org.json.JSONObject

/**
 * Вариант обработки текста: кнопка в панели и задание для модели. [chain]: берёт не исходный текст, а уже обработанный;
 * так переводы переводят то, что получилось после выбора стиля.
 */
class Style(val id: String, val emoji: String, val name: String, val prompt: String, val chain: Boolean = false) {
    val label get() = "$emoji  $name"
}

/** Список вариантов. Стандартные можно менять и удалять так же, как свои. */
object Styles {
    val standard = listOf(
        Style("improve", "✨", "Улучшить", "Исправь ослышки, орфографию и пунктуацию. Убери слова-паразиты, повторы и оговорки; если автор " +
            "поправил сам себя, оставь только исправленный вариант. Сохрани смысл, тон и слова автора, ничего не добавляй."),
        Style("structure", "🧩", "Структурно", "Сделай текст понятным и структурным: короткие абзацы, каждый об одной мысли, перечисления " +
            "оформи списком с дефисами. Исправь ошибки, убери повторы и слова-паразиты, сохрани все факты."),
        Style("short", "🎯", "Коротко", "Сократи текст до сути: оставь главное, все важные имена, числа, даты и просьбы. Исправь ошибки, " +
            "пиши естественно, а не телеграфным стилем."),
        Style("formal", "💼", "По-деловому", "Перепиши вежливым деловым языком, уместным в рабочей переписке, без канцелярита и лишней " +
            "торжественности. Исправь ошибки, сохрани смысл и все факты."),
        Style("friendly", "😊", "Дружески", "Перепиши тепло и просто, как сообщение хорошему знакомому. Исправь ошибки, сохрани смысл и все факты, " +
            "не перебарщивай с восклицаниями и эмодзи."),
        Style("english", "🌍", "На английский", "Переведи на естественный современный английский, сохрани тон. Исправь ослышки, если смысл " +
            "понятен из контекста.", chain = true),
    )

    var all: List<Style>
        get() = Prefs.sp.getString("styles", null)?.let { runCatching { parse(it) }.getOrNull() } ?: standard
        private set(v) = Prefs.sp.edit().putString("styles", format(v)).apply()

    /** Последний выбранный: он на главной кнопке. */
    var current: Style?
        get() = all.let { l -> l.firstOrNull { it.id == Prefs.sp.getString("style", null) } ?: l.firstOrNull() }
        set(v) = Prefs.sp.edit().putString("style", v?.id).apply()

    fun save(s: Style) { all = all.let { l -> if (l.any { it.id == s.id }) l.map { if (it.id == s.id) s else it } else l + s } }

    fun delete(id: String) { all = all.filter { it.id != id } }

    /** Возвращает стандартные варианты к исходному виду, свои не трогает. */
    fun restore() { all = standard + all.filter { s -> standard.none { it.id == s.id } } }

    fun format(l: List<Style>) = JSONArray().apply {
        l.forEach { put(JSONObject().put("id", it.id).put("emoji", it.emoji).put("name", it.name).put("prompt", it.prompt).put("chain", it.chain)) }
    }.toString()

    fun parse(s: String) = JSONArray(s).let { a ->
        (0 until a.length()).map(a::getJSONObject).map {
            val id = it.getString("id")
            Style(id, it.getString("emoji"), it.getString("name"), it.getString("prompt"),
                it.optBoolean("chain", standard.any { s -> s.id == id && s.chain })) // до версии 1.3 этой настройки не было
        }
    }
}
