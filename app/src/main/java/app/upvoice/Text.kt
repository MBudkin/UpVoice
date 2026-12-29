package app.upvoice

import org.json.JSONArray

/** Собирает текст из событий сессии tinyasr (формат описан в tinyasr.h). */
class Transcript {
    private val committed = StringBuilder()
    private var open = ""

    val text: String get() = joinWords(committed, open)

    /** Возвращает true, если событие принесло новый текст. */
    fun apply(json: String): Boolean {
        val before = text
        val events = JSONArray(json)
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            when (e.getString("type")) {
                "commit" -> { append(committed, e.getJSONArray("words")); open = "" }
                "replace" -> { committed.setLength(0); append(committed, e.getJSONArray("words")); open = "" }
                "partial" -> open = StringBuilder().also {
                    append(it, e.getJSONArray("open"))
                    append(it, e.getJSONArray("tail"))
                }.toString()
            }
        }
        return text != before
    }

    /** Дописывает готовые слова: так приходит расшифровка файла. */
    fun add(words: JSONArray) = append(committed, words)

    private fun append(to: StringBuilder, words: JSONArray) {
        for (i in 0 until words.length()) {
            val w = words.getJSONObject(i)
            if (to.isNotEmpty() && !w.optBoolean("join")) to.append(' ')
            to.append(w.getString("text"))
        }
    }

    private fun joinWords(a: CharSequence, b: String) = when {
        a.isEmpty() -> b
        b.isEmpty() -> a.toString()
        else -> "$a $b"
    }
}

/** Итоговый текст: без многоточия, которое модель ставит, если запись остановили посреди фразы. */
fun finalText(raw: String): String = raw.trim().removeSuffix("...").trimEnd()

/**
 * Готовит [text] к вставке после [before] (текст слева от курсора; null, если он неизвестен): ставит пробел и убирает
 * заглавную букву, когда диктовка продолжает начатое предложение.
 */
fun fitAfter(before: CharSequence?, text: String): String {
    if (before.isNullOrEmpty() || text.isEmpty()) return text
    val last = before.last()
    val prev = before.trimEnd(' ', '\u00A0').lastOrNull()
    val continues = prev != null && (prev.isLetterOrDigit() || prev in ",;-–—")
    val word = text.takeWhile { !it.isWhitespace() }.trimEnd(',', '.', '!', '?', ':', ';')
    // аббревиатуры (США) и английское I не трогаем
    val plainCapital = word.length > 1 && word[0].isUpperCase() && word.drop(1).none { it.isUpperCase() } && !word.startsWith("I'")
    val single = word.length == 1 && word[0].isUpperCase() && word[0] != 'I'
    val body = if (continues && (plainCapital || single)) text.replaceFirstChar { it.lowercaseChar() } else text
    val glue = last.isWhitespace() || last in "([{«\"'„“/@#" || body[0] in ",.!?:;)"
    return if (glue) body else " $body"
}

/**
 * То же для вставки в середину: [after] это текст справа. Если он продолжает предложение, точка в конце надиктованного
 * лишняя, а перед словом нужен пробел.
 */
fun fitBetween(before: CharSequence?, text: String, after: CharSequence): String {
    val fitted = fitAfter(before, text)
    val next = after.trimStart(' ', '\u00A0').firstOrNull()
    if (fitted.isEmpty() || next == null) return fitted
    val body = if ((next.isLowerCase() || next in ",.!?:;") && !fitted.endsWith("..")) fitted.removeSuffix(".") else fitted
    return if (after[0].isLetterOrDigit() || after[0] in "([{«\"„“") "$body " else body
}

/** Границы слова в позиции [at]; пустой диапазон, если там не слово. */
fun wordAt(s: CharSequence, at: Int): IntRange {
    var a = at.coerceIn(0, s.length)
    var b = a
    while (a > 0 && s[a - 1].isLetterOrDigit()) a--
    while (b < s.length && s[b].isLetterOrDigit()) b++
    return a until b
}

/** Кусок поля, который сейчас переписывает диктовка. Правки человека вокруг него сдвигают границы. */
class LiveRegion(var start: Int, var end: Int) {
    /** Уже вставляли текст. */
    var written = false

    /** Человек заменил [before] символов с позиции [at] на [count]. false: правка задела сам кусок. */
    fun shift(at: Int, before: Int, count: Int): Boolean {
        if (at >= end) return true
        if (at + before > start) return false
        start += count - before
        end += count - before
        return true
    }
}

/** Что заменить в [old], чтобы получить [new]: общие начало и конец не трогаем, чтобы курсор и клавиатура не сбивались. */
fun difference(old: CharSequence, new: CharSequence): IntRange? {
    val max = minOf(old.length, new.length)
    var a = 0
    while (a < max && old[a] == new[a]) a++
    if (a == old.length && a == new.length) return null
    var b = 0
    while (b < max - a && old[old.length - 1 - b] == new[new.length - 1 - b]) b++
    // не разрезать суррогатную пару (эмодзи)
    if (a > 0 && Character.isHighSurrogate(new[a - 1])) a--
    if (b > 0 && Character.isLowSurrogate(new[new.length - b])) b--
    return a until old.length - b
}
