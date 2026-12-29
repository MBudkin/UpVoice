package app.upvoice

import java.io.File
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Держит загруженную модель. Всё, что касается tinyasr, выполняется в одном потоке [thread]: объекты библиотеки не
 * потокобезопасны, а сам поток закреплён на быстрых ядрах. Модель занимает ~45 МБ и выгружается через несколько минут
 * без диктовки.
 */
object Engine {
    private const val IDLE_MINUTES = 3L

    private val thread = ScheduledThreadPoolExecutor(1) { Thread(it, "asr").apply { priority = Thread.MAX_PRIORITY } }
        .apply { removeOnCancelPolicy = true }
    private var models = 0L
    private var sessions = 0
    private var unload: ScheduledFuture<*>? = null

    fun post(task: () -> Unit) = thread.execute(task)

    /** Загружает модель заранее, чтобы первая диктовка началась без ожидания. */
    fun warmUp() = post {
        runCatching { load() }
        scheduleUnload()
    }

    private fun load() {
        if (models != 0L) return
        val p = ModelStore.prepare()
        models = try {
            Native.load(p.asr.path, p.vad.path, p.para.path)
        } catch (e: IllegalStateException) {
            if (ModelStore.currentSha == BuildConfig.MODEL_SHA) throw e
            ModelStore.restoreBundled()
            val b = ModelStore.prepare()
            Native.load(b.asr.path, b.vad.path, b.para.path)
        }
    }

    private fun free() {
        if (models != 0L) Native.free(models)
        models = 0L
    }

    private fun scheduleUnload() {
        unload?.cancel(false)
        unload = if (sessions > 0) null else thread.schedule({ if (sessions == 0) free() }, IDLE_MINUTES, TimeUnit.MINUTES)
    }

    /** Только из потока [thread]. */
    fun openSession(lang: Lang): Long {
        load()
        return Native.sessionNew(models, lang.code).also { sessions++; scheduleUnload() }
    }

    /** Только из потока [thread]. */
    fun closeSession(s: Long) {
        Native.sessionFree(s)
        sessions--
        scheduleUnload()
    }

    /** Выполняет [task] в потоке [thread] и ждёт. Файл распознаётся мелкими шагами, чтобы диктовка могла вклиниться. */
    fun <T> call(task: () -> T): T = try {
        thread.submit(java.util.concurrent.Callable { task() }).get()
    } catch (e: java.util.concurrent.ExecutionException) {
        throw e.cause ?: e
    }

    /** Только из потока [thread]. */
    fun openFile(lang: Lang): Long {
        load()
        return Native.fileNew(models, lang.code).also { sessions++; scheduleUnload() }
    }

    /** Только из потока [thread]. */
    fun closeFile(f: Long) {
        Native.fileFree(f)
        sessions--
        scheduleUnload()
    }

    /** Пробует открыть скачанную модель [file]; если получилось, она становится текущей. null: успех, иначе причина. */
    fun install(file: File, sha: String, done: (String?) -> Unit) = post {
        if (sessions > 0) {
            if (sha != ModelStore.currentSha) file.delete()
            return@post done("идёт распознавание, повторите позже")
        }
        free()
        val error = runCatching {
            val p = ModelStore.prepare()
            val m = Native.load(file.path, p.vad.path, p.para.path)
            try {
                Lang.entries.forEach { Native.sessionFree(Native.sessionNew(m, it.code)) }
            } catch (e: Throwable) {
                Native.free(m)
                throw e
            }
            models = m
            ModelStore.use(sha)
        }.exceptionOrNull()
        if (error != null && sha != ModelStore.currentSha) file.delete()
        scheduleUnload()
        done(error?.let { it.message ?: it.toString() })
    }
}
