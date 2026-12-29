package app.upvoice

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Process

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        // разбор файлов идёт в изолированном процессе, там системные службы недоступны
        if (!Process.isIsolated()) Updater.schedule(this)
    }

    companion object {
        lateinit var instance: App
            private set
    }
}

/** Языки распознавания: код и подпись на кнопке. */
enum class Lang(val code: String, val chip: String, val title: String) {
    RU("ru", "РУС", "Русский"),
    EN("en", "ENG", "English");

    fun next() = entries[(ordinal + 1) % entries.size]
}

object Prefs {
    val sp: SharedPreferences by lazy { App.instance.getSharedPreferences("upvoice", Context.MODE_PRIVATE) }

    var lang: Lang
        get() = Lang.entries.firstOrNull { it.code == sp.getString("lang", null) } ?: Lang.RU
        set(v) = sp.edit().putString("lang", v.code).apply()

    /** Вставлять текст самому, когда человек договорил и молчит. */
    var autoStop: Boolean
        get() = sp.getBoolean("auto_stop", false)
        set(v) = sp.edit().putBoolean("auto_stop", v).apply()

    /** После вставки снова показывать обычную клавиатуру; иначе она остаётся спрятанной до следующего касания поля. */
    var keyboardAfter: Boolean
        get() = sp.getBoolean("keyboard_after", true)
        set(v) = sp.edit().putBoolean("keyboard_after", v).apply()

    /** Размер текста в панели, sp. */
    var textSize: Int
        get() = sp.getInt("text_size", 17)
        set(v) = sp.edit().putInt("text_size", v).apply()

    // ---- ИИ: у каждого сервиса свои адрес, ключ и модель ----

    var provider: Provider
        get() = Provider.entries.firstOrNull { it.id == sp.getString("ai", null) } ?: Provider.OPENROUTER
        set(v) = sp.edit().putString("ai", v.id).apply()

    /** Настройка выбранного сервиса; [name]: url, key, model, effort, efforts. */
    fun ai(name: String): String? = sp.getString("${provider.id}_$name", null)
    fun ai(name: String, value: String?) = sp.edit().putString("${provider.id}_$name", value).apply()

    val aiConfig: AiConfig
        get() = AiConfig(
            provider, ai("url").orEmpty().ifEmpty { provider.url }, ai("key").orEmpty(), ai("model").orEmpty(),
            Effort.options(ai("efforts")).firstOrNull { it.name == ai("effort") } ?: Effort.AUTO,
        )
}
