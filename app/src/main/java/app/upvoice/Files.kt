package app.upvoice

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/** Сохранённая расшифровка. [done] false: работа прервалась, есть только начало. */
class Record(val id: Long, val name: String, val text: String, val done: Boolean)

/** Расшифровки лежат в закрытой папке приложения, по файлу на каждую. */
object Records {
    private val dir get() = File(App.instance.filesDir, "records").apply { mkdirs() }
    private fun file(id: Long) = File(dir, "$id.json")

    fun all(): List<Record> = dir.listFiles().orEmpty().mapNotNull { it.name.removeSuffix(".json").toLongOrNull()?.let(::get) }.sortedByDescending { it.id }

    fun get(id: Long): Record? = runCatching {
        val o = JSONObject(file(id).readText())
        Record(id, o.getString("name"), o.getString("text"), o.getBoolean("done"))
    }.getOrNull()

    /** false: не сохранилось, например кончилось место. */
    fun save(r: Record): Boolean = runCatching {
        val tmp = File(dir, "${r.id}.tmp")
        tmp.writeText(JSONObject().put("name", r.name).put("text", r.text).put("done", r.done).toString())
        java.nio.file.Files.move(tmp.toPath(), file(r.id).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }.onFailure { Log.e("UpVoice", "save", it) }.isSuccess

    fun delete(id: Long) { file(id).delete() }
}

/** Очередь файлов на расшифровку, по одному за раз. Всё в главном потоке, пока идёт работа, живёт [FilesService]. */
object Files : FileJob.Listener {
    class Item(val id: Long, val name: String, val file: ParcelFileDescriptor)

    /** Уведомления об изменениях очереди и хода работы. */
    val listeners = CopyOnWriteArraySet<() -> Unit>()

    private val main = Handler(Looper.getMainLooper())
    private var opener = Executors.newSingleThreadExecutor()
    private val queue = ArrayDeque<Item>()
    private var opening = 0
    /** Меняется, когда всё отменили: файлы, которые ещё открываются, уже не нужны. */
    @Volatile private var round = 0
    private var savedAt = 0

    var item: Item? = null
        private set
    var job: FileJob? = null
        private set
    /** Последняя готовая расшифровка, которую ещё не показали. */
    var fresh: Long? = null
    /** Что не получилось: по строке на файл. */
    var error: String? = null

    val waiting get() = queue.size + opening
    val busy get() = item != null || waiting > 0

    fun add(c: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        error = if (Updater.installing) "Сейчас устанавливается обновление UpVoice. Отправьте файл ещё раз через минуту." else null
        if (Updater.installing) return changed()
        opening += uris.size
        startService(c, uris)
        val mine = round
        for (u in uris) opener.execute {
            if (mine != round) return@execute
            val found = runCatching { open(u) { mine != round } }
            main.post {
                if (mine != round) {
                    found.getOrNull()?.file?.close()
                    return@post
                }
                opening--
                found.onSuccess { queue += it }.onFailure { Log.w("UpVoice", "open", it); fail("Не удалось открыть файл.") }
                next()
            }
        }
        changed()
    }

    /** Служба запускается сразу, пока экран открыт: из фона Android этого уже не разрешит. */
    private fun startService(c: Context, uris: List<Uri>) {
        val i = Intent(c, FilesService::class.java)
        // вместе с файлами: доступ к ним сохранится, даже если экран закроют раньше, чем они откроются
        val withFiles = Intent(i).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        withFiles.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        runCatching { c.startForegroundService(withFiles) }.recoverCatching { c.startForegroundService(i) }
            .onFailure { Log.w("UpVoice", "service", it) }
    }

    /** Поток [opener]. Файл из облака может отдаваться потоком без перемотки, тогда он сначала скачивается во временный. */
    private fun open(u: Uri, stopped: () -> Boolean): Item {
        val r = App.instance.contentResolver
        require(u.scheme == ContentResolver.SCHEME_CONTENT)
        val name = name(r, u)
        val from = r.openFileDescriptor(u, "r") ?: throw IOException("no file")
        val direct = runCatching { Os.lseek(from.fileDescriptor, 0, OsConstants.SEEK_CUR) }.isSuccess
        if (direct) return Item(newId(), name, from)
        val copy = File.createTempFile("input", null, App.instance.cacheDir)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(from).use { i ->
                copy.outputStream().use { o ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        if (stopped()) throw IOException("cancelled")
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                    }
                }
            }
            return Item(newId(), name, ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY))
        } finally {
            copy.delete() // открытый файл доступен и после удаления, а место освободится само
        }
    }

    private var lastId = 0L
    @Synchronized private fun newId(): Long { lastId = maxOf(lastId + 1, System.currentTimeMillis()); return lastId }

    private fun name(r: ContentResolver, u: Uri): String = runCatching {
        r.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()?.ifBlank { null } ?: "Запись"

    private fun next() {
        if (item == null) queue.removeFirstOrNull()?.let { item = it; begin(it) }
        changed()
    }

    private fun begin(i: Item) {
        savedAt = 0
        job = FileJob(App.instance, i.file, Prefs.lang, this).also { it.start() }
    }

    /** Меняет язык и начинает текущий файл заново. */
    fun changeLang(l: Lang) {
        if (l == Prefs.lang) return
        Prefs.lang = l
        val i = item ?: return
        job?.cancel()
        begin(i)
        changed()
    }

    /** Прекращает текущий файл; распознанное начало остаётся в списке. */
    fun cancel() {
        val j = job ?: return cancelAll()
        j.cancel()
        if (j.text.isNotEmpty()) save(j, false)
        end()
    }

    fun cancelAll() {
        round++
        // облако могло зависнуть на открытии файла: следующие файлы ждать его не должны
        if (opening > 0) { opener.shutdownNow(); opener = Executors.newSingleThreadExecutor() }
        opening = 0
        queue.forEach { it.file.close() }
        queue.clear()
        if (job != null) cancel() else changed()
    }

    private fun save(j: FileJob, done: Boolean) = item?.let { Records.save(Record(it.id, it.name, j.text, done)) } == true

    override fun onProgress() {
        val j = job ?: return
        if (j.text.length > savedAt + 1500) { // если процесс убьют, начало не пропадёт
            savedAt = j.text.length
            save(j, false)
        }
        changed()
    }

    override fun onEnd(error: String?) {
        val j = job ?: return
        val i = item ?: return
        if (error == null) {
            if (save(j, true)) fresh = i.id else {
                val copied = runCatching { App.instance.copy(j.text) }.isSuccess
                fail("${i.name}: не хватило места, чтобы сохранить расшифровку. " + if (copied) "Текст скопирован." else "Сохранилось только начало.")
            }
        } else {
            if (j.text.isNotEmpty()) save(j, false)
            fail("${i.name}: $error")
        }
        end()
    }

    private fun fail(s: String) { error = listOfNotNull(error, s).joinToString("\n") }

    private fun end() {
        item?.file?.close()
        item = null
        job = null
        next()
    }

    private fun changed() = listeners.forEach { it() }
}
