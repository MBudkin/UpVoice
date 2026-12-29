package app.upvoice

/**
 * Версии текста вокруг обработок ИИ. Нетронутый результат помнит, из чего он получен: следующий вариант обработки берёт
 * тот же исходный текст, а не пересказ пересказа. Перевод берёт готовый текст, каким он был до перевода. Если человек
 * результат поправил, исходным становится поправленный.
 */
class History {
    /** [source]: исходный текст; [ready]: обработанный, но ещё не переведённый. */
    private class Version(val text: String, val source: String = text, val ready: String = text)

    private val versions = ArrayList<Version>()
    private var at = -1

    /** Человек изменил текст после последней версии. Пробелы по краям не считаются. */
    private fun edited(now: String) = now.trim() != versions[at].text.trim()

    /** Что отдать на обработку, если в поле сейчас [now]. [chain]: вариант продолжает предыдущий, как перевод. */
    fun source(now: String, chain: Boolean) = when {
        at < 0 || edited(now) -> now
        chain -> versions[at].ready
        else -> versions[at].source
    }

    /** ИИ заменил [shown] на [result]. */
    fun processed(shown: String, result: String, chain: Boolean) {
        val made = Version(result, source(shown, false), if (chain) source(shown, true) else result)
        if (at < 0 || edited(shown)) add(Version(shown))
        if (edited(result)) add(made)
    }

    fun canUndo(now: String) = at > 0 || at == 0 && edited(now)

    fun canRedo(now: String) = at < versions.lastIndex && !edited(now)

    /** Предыдущий текст. Правки, сделанные после последней версии, тоже можно вернуть через [redo]. */
    fun undo(now: String): String {
        if (!canUndo(now)) return now
        if (edited(now)) {
            if (now.isBlank()) return versions[at].text
            add(Version(now))
        }
        return versions[--at].text
    }

    fun redo(now: String) = if (canRedo(now)) versions[++at].text else now

    private fun add(v: Version) {
        while (versions.lastIndex > at) versions.removeAt(versions.lastIndex)
        versions += v
        at++
    }
}
