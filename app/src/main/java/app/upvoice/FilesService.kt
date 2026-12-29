package app.upvoice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.util.Log

/** Держит приложение живым, пока расшифровываются файлы: можно уйти в другое приложение или погасить экран. */
class FilesService : Service() {
    private val notes by lazy { getSystemService(NotificationManager::class.java) }
    private var lock: PowerManager.WakeLock? = null
    private var shown = ""
    private val update: () -> Unit = ::refresh

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        notes.createNotificationChannel(NotificationChannel(CHANNEL, "Расшифровка файлов", NotificationManager.IMPORTANCE_LOW))
        notes.cancel(DONE)
        lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "upvoice:files").apply { acquire(6 * 3600_000L) }
        foreground() // до подписки: остановиться, не став видимой, службе нельзя
        Files.listeners += update
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        foreground()
        refresh()
        return START_NOT_STICKY
    }

    private fun foreground() {
        try {
            when {
                Build.VERSION.SDK_INT >= 35 -> startForeground(WORK, work(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
                Build.VERSION.SDK_INT >= 29 -> startForeground(WORK, work(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else -> startForeground(WORK, work())
            }
        } catch (e: Exception) {
            Log.w("UpVoice", "foreground", e) // без уведомления работа идёт, пока приложение на экране
        }
    }

    /** Android 15+ ограничивает такую работу шестью часами в сутки. */
    override fun onTimeout(startId: Int, type: Int) {
        Files.cancelAll()
        stopSelf()
    }

    override fun onDestroy() {
        Files.listeners -= update
        lock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private fun refresh() {
        if (Files.busy) {
            val s = status()
            if (s != shown) notes.notify(WORK, work()) // чаще раза на процент обновлять незачем
            shown = s
            return
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (!FilesActivity.visible) {
            val ok = Files.fresh != null
            val title = if (!ok) "Не удалось расшифровать" else if (Files.error == null) "Расшифровка готова" else "Расшифрованы не все файлы"
            notes.notify(DONE, note(title).setAutoCancel(true).setContentText(Files.error ?: Files.fresh?.let(Records::get)?.name).build())
        }
        stopSelf()
    }

    private fun status() = "${Files.item?.name.orEmpty()} ${percent() ?: ""} ${Files.waiting}"

    private fun percent() = Files.job?.progress?.let { (it * 100).toInt() }

    private fun work(): Notification {
        val p = percent()
        return note(Files.item?.name ?: "Открываю файл…").setOngoing(true).setOnlyAlertOnce(true)
            .setContentText(if (p == null) "Расшифровываю…" else "Расшифровываю, $p%").setProgress(100, p ?: 0, p == null).build()
    }

    private fun note(title: String) = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_mic).setContentTitle(title)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, FilesActivity::class.java), PendingIntent.FLAG_IMMUTABLE))

    private companion object {
        const val CHANNEL = "files"
        const val WORK = 1
        const val DONE = 2
    }
}
