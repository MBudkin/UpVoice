package app.upvoice

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Выпуск приложения на GitHub. */
class Release(val version: String, val notes: String, val url: String, val size: Long, val sha256: String) {
    fun toJson() = JSONObject().put("version", version).put("notes", notes).put("url", url).put("size", size).put("sha256", sha256).toString()

    companion object {
        fun fromJson(s: String) = JSONObject(s).run { Release(getString("version"), getString("notes"), getString("url"), getLong("size"), getString("sha256")) }

        /** Ответ GitHub API releases/latest. */
        fun parse(s: String): Release {
            val o = JSONObject(s)
            val files = o.getJSONArray("assets")
            val apk = (0 until files.length()).map(files::getJSONObject).firstOrNull { it.getString("name").endsWith(".apk") }
                ?: throw IOException("в выпуске нет APK")
            val digest = apk.optString("digest")
            if (!digest.startsWith("sha256:") || !apk.getString("browser_download_url").startsWith("https://")) throw IOException("неполное описание выпуска")
            return Release(o.getString("tag_name").removePrefix("v"), o.optString("body").trim(), apk.getString("browser_download_url"),
                apk.getLong("size"), digest.removePrefix("sha256:"))
        }

        /** 1.10 новее 1.9. */
        fun newer(a: String, b: String): Boolean {
            val x = a.split('.').map { it.toIntOrNull() ?: 0 }
            val y = b.split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
                if (d != 0) return d > 0
            }
            return false
        }
    }
}

/**
 * Обновление приложения изнутри: выпуск берётся с GitHub, ставит его сам Android. Подпись новой версии система сверяет
 * с установленной, поэтому чужой APK под видом обновления не встанет.
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/MBudkin/UpVoice/releases/latest"
    private const val MAX_BYTES = 300L shl 20
    private const val JOB = 1

    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean()

    /** Новости для экрана; приходят в главном потоке. */
    val listeners = CopyOnWriteArraySet<() -> Unit>()

    /** Ход проверки или установки; null: показывать нечего. */
    @Volatile var status: String? = null
        private set
    /** Доля скачанного 0..1, пока идёт загрузка. */
    @Volatile var progress: Float? = null
        private set
    val working get() = busy.get()

    /** Сессия установщика, ответа которой ждём; -1: такой нет. */
    @Volatile private var session = -1
    /** Файл уже у Android: приложение вот-вот закроется, начинать новую работу нельзя. */
    @Volatile var installing = false
        private set
    /** Окно Android «Обновить приложение?», если система решила спросить. Открыть его можно только с видимого экрана. */
    var confirm: Intent? = null
        private set
    private var confirmShown = false

    var auto: Boolean
        get() = Prefs.sp.getBoolean("auto_update", true)
        set(v) { Prefs.sp.edit().putBoolean("auto_update", v).apply(); schedule(App.instance) }

    /** Выпуск новее установленного, если он известен. */
    val found: Release?
        get() = Prefs.sp.getString("release", null)?.let { runCatching { Release.fromJson(it) }.getOrNull() }
            ?.takeIf { Release.newer(it.version, BuildConfig.VERSION_NAME) }

    private fun tell(s: String?, part: Float? = null) {
        status = s
        progress = part
        main.post { listeners.forEach { it() } }
    }

    /** Проверка раз в сутки, даже если приложение не открывали. */
    fun schedule(c: Context) {
        val jobs = c.getSystemService(JobScheduler::class.java)
        if (!auto) return jobs.cancel(JOB)
        if (jobs.getPendingJob(JOB) != null) return
        runCatching {
            jobs.schedule(JobInfo.Builder(JOB, ComponentName(c, UpdateJob::class.java)).setPeriodic(24 * 3600_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        }.onFailure { Log.w("UpVoice", "schedule", it) }
    }

    /** Спрашивает GitHub. Сеть, не главный поток. */
    @Synchronized fun fetch(): Release? {
        val c = ModelStore.open(LATEST)
        val r = Release.parse(try { c.inputStream.reader().readText() } finally { c.disconnect() })
        Prefs.sp.edit().putString("release", r.toJson()).putLong("release_checked", System.currentTimeMillis()).apply()
        return found
    }

    /** [quiet]: проверка сама по себе при открытии, не чаще раза в 6 часов и без сообщений об ошибке. */
    fun check(quiet: Boolean) {
        if (quiet && (!auto || System.currentTimeMillis() - Prefs.sp.getLong("release_checked", 0) in 0..6 * 3600_000L)) return
        if (!busy.compareAndSet(false, true)) return
        if (!quiet) tell("Проверяю…")
        thread {
            val r = runCatching { fetch() }
            busy.set(false)
            val e = r.exceptionOrNull()
            if (e != null) Log.w("UpVoice", "update", e)
            tell(when {
                quiet -> null
                e != null -> "Не удалось проверить: ${e.message ?: "нет сети"}"
                r.getOrNull() == null -> "Стоит последняя версия"
                else -> null
            })
        }
    }

    /** Скачивает [r] прямо в установщик Android и запускает установку. */
    fun install(c: Context, r: Release) {
        if (!busy.compareAndSet(false, true)) return
        confirm = null
        session = -1
        tell("Скачиваю…", 0f)
        thread {
            val installer = c.packageManager.packageInstaller
            var id = -1
            try {
                if (r.size !in 1..MAX_BYTES) throw IOException("странный размер файла")
                installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } } // остатки прошлых попыток
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(c.packageName)
                params.setSize(r.size)
                // Android 12+: своё же приложение можно обновить без лишнего вопроса
                if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                id = installer.createSession(params)
                session = id
                installer.openSession(id).use { open ->
                    val sha = MessageDigest.getInstance("SHA-256")
                    val net = ModelStore.open(r.url)
                    try {
                        open.openWrite("base.apk", 0, r.size).use { to ->
                            var shown = -1
                            DigestInputStream(net.inputStream, sha).use { from ->
                                ModelStore.copyExactly(from, to, r.size) { f ->
                                    val percent = (f * 100).toInt()
                                    if (percent != shown) { shown = percent; tell("Скачиваю… $percent%", f) }
                                }
                            }
                            open.fsync(to)
                        }
                    } finally {
                        net.disconnect()
                    }
                    if (sha.digest().joinToString("") { "%02x".format(it) } != r.sha256) throw IOException("файл повреждён при скачивании")
                    val back = Intent(c, UpdateReceiver::class.java).setAction(UpdateReceiver.STATUS)
                    // система дописывает в этот Intent результат, поэтому он изменяемый
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val answer = PendingIntent.getBroadcast(c, id, back, flags).intentSender
                    // установка закроет приложение, поэтому расшифровка файлов сначала доделывается; очередь живёт в главном потоке
                    while (!onMain {
                            if (!Files.busy) {
                                installing = true
                                tell("Устанавливаю. Приложение закроется и обновится само.")
                                open.commit(answer)
                            }
                            installing
                        }) {
                        tell("Скачано. Установлю, когда закончится расшифровка файлов.")
                        Thread.sleep(1000)
                    }
                    main.postDelayed({ if (installing && session == id) finished("Android не ответил. Попробуйте ещё раз.") }, 180_000)
                }
            } catch (e: Exception) {
                Log.w("UpVoice", "install", e)
                if (id != -1) runCatching { installer.abandonSession(id) }
                finished("Не получилось: ${e.message ?: "нет сети"}")
            }
        }
    }

    private fun <T> onMain(f: () -> T): T = FutureTask(f).also(main::post).get()

    private fun finished(message: String?) {
        session = -1
        installing = false
        main.post { confirm = null }
        busy.set(false)
        tell(message)
    }

    /** Установщик ответил. Главный поток. При успехе Android просто перезапускает приложение. */
    fun answered(c: Context, i: Intent) {
        // отказ по прошлой, уже брошенной попытке нынешнюю не касается
        val id = i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (id != session && (session != -1 || working)) return
        when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return finished("Android не показал окно установки.")
                session = id
                installing = false
                busy.set(false)
                confirm = ask
                confirmShown = false
                // экран открыт: он сам покажет окно; иначе зовём обратно уведомлением
                if (listeners.isEmpty()) notify(c, "Обновление скачано", "Нажмите, чтобы установить")
                tell("Осталось подтвердить установку.")
            }
            PackageInstaller.STATUS_SUCCESS -> finished(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> finished("Установка отменена.")
            PackageInstaller.STATUS_FAILURE_STORAGE -> finished("Не хватает места.")
            else -> {
                Log.w("UpVoice", "installer $s: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                finished("Android не установил обновление (код $s).")
            }
        }
    }

    /** Показывает окно подтверждения с экрана [a]. [auto]: само, один раз; иначе по кнопке. */
    fun askConfirm(a: Activity, auto: Boolean) {
        val ask = confirm ?: return
        if (auto && confirmShown) return
        if (Files.busy) return if (auto) Unit else tell("Сначала дождитесь конца расшифровки файлов.")
        confirmShown = true
        runCatching { a.startActivity(ask) }.onFailure { Log.w("UpVoice", "confirm", it); finished("Android не показал окно установки. Попробуйте ещё раз.") }
    }

    // ---- уведомления ----

    /** false: уведомления выключены, человек его не увидел. */
    fun notify(c: Context, title: String, text: String): Boolean {
        val notes = c.getSystemService(NotificationManager::class.java)
        notes.createNotificationChannel(NotificationChannel("updates", "Обновления", NotificationManager.IMPORTANCE_DEFAULT))
        notes.notify(3, Notification.Builder(c, "updates").setSmallIcon(R.drawable.ic_mic).setContentTitle(title).setContentText(text).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build())
        return notes.areNotificationsEnabled() && notes.getNotificationChannel("updates")?.importance != NotificationManager.IMPORTANCE_NONE
    }
}

/** Ежедневная проверка в фоне: о каждой новой версии напоминает один раз. */
class UpdateJob : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        thread {
            runCatching {
                val r = Updater.fetch() ?: return@runCatching
                if (stopped || !Updater.auto || Prefs.sp.getString("release_told", null) == r.version) return@runCatching
                if (Updater.notify(this, "Вышла UpVoice ${r.version}", "Нажмите, чтобы посмотреть и обновить")) Prefs.sp.edit().putString("release_told", r.version).apply()
            }.onFailure { Log.w("UpVoice", "update job", it) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return false
    }
}

/** Ответы установщика и сигнал, что приложение уже обновилось. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> Updater.notify(c, "UpVoice обновлён", "Теперь версия ${BuildConfig.VERSION_NAME}")
            STATUS -> Updater.answered(c, i)
        }
    }

    companion object { const val STATUS = "app.upvoice.INSTALL_STATUS" }
}

/** Разрешил ли пользователь этому приложению ставить APK. */
fun Context.mayInstall(): Boolean = packageManager.canRequestPackageInstalls()
