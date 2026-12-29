package app.upvoice

import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Файлы модели. Первая версия лежит внутри APK, новые берутся прямо из репозитория tinyasr: у файла там есть git-хеш,
 * по нему видно, что модель изменилась, и им же проверяется скачанное.
 */
object ModelStore {
    private const val LISTING = "https://api.github.com/repos/dkaraush/tinyasr/contents/models"
    private const val NAME = "en-ru-uk.tzf.gz"
    private const val MAX_BYTES = 200L shl 20

    class Remote(val sha: String, val size: Long, val url: String)
    class Paths(val asr: File, val vad: File, val para: File)

    private val dir get() = File(App.instance.noBackupFilesDir, "model").apply { mkdirs() }
    private fun asrFile(sha: String) = File(dir, "asr-$sha.tzf")

    /** Хеш модели, которая сейчас используется. */
    val currentSha: String get() = Prefs.sp.getString("model", null) ?: BuildConfig.MODEL_SHA

    /** Распаковывает модель из APK при первом запуске и после обновления приложения. Поток [Engine]. */
    fun prepare(): Paths {
        val vad = File(dir, "vad.onnx")
        val para = File(dir, "para.tpar")
        val fresh = Prefs.sp.getString("bundled", null) == BuildConfig.MODEL_SHA &&
            Prefs.sp.getInt("bundled_version", 0) == BuildConfig.VERSION_CODE
        if (!fresh || !vad.exists() || !para.exists() || !asrFile(currentSha).exists()) {
            unpack("vad.bin", vad)
            unpack("para.bin", para)
            restoreBundled()
        }
        return Paths(asrFile(currentSha), vad, para)
    }

    /** Возвращает модель из APK, например если скачанная не открылась. */
    fun restoreBundled() {
        unpack("asr.bin", asrFile(BuildConfig.MODEL_SHA))
        Prefs.sp.edit().putString("bundled", BuildConfig.MODEL_SHA)
            .putInt("bundled_version", BuildConfig.VERSION_CODE).commit()
        use(BuildConfig.MODEL_SHA)
    }

    /** Делает модель [sha] текущей и удаляет остальные. */
    fun use(sha: String) {
        Prefs.sp.edit().putString("model", sha).commit()
        dir.listFiles()?.filter { it.name.startsWith("asr-") && it != asrFile(sha) }?.forEach { it.delete() }
    }

    private fun unpack(asset: String, to: File) =
        writeAtomically(to) { out -> GZIPInputStream(App.instance.assets.open(asset)).use { it.copyTo(out) } }

    private fun writeAtomically(to: File, body: (OutputStream) -> Unit) {
        val tmp = File(to.path + ".tmp")
        try {
            tmp.outputStream().use(body)
            if (!tmp.renameTo(to)) throw IOException("rename ${to.name}")
        } finally {
            tmp.delete()
        }
    }

    /** Запрос GET; вызвавший закрывает соединение сам. */
    fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "Mozilla/5.0")
        if (responseCode != 200) {
            disconnect()
            throw IOException("сервер ответил ошибкой $responseCode")
        }
    }

    /** Новая модель в репозитории или null, если стоит последняя. Сеть, не главный поток. */
    fun check(): Remote? {
        val c = open(LISTING)
        val list = try { JSONArray(c.inputStream.reader().readText()) } finally { c.disconnect() }
        val f = (0 until list.length()).map(list::getJSONObject).firstOrNull { it.getString("name") == NAME }
            ?: throw IOException("модель не найдена в репозитории")
        val r = Remote(f.getString("sha"), f.getLong("size"), f.getString("download_url"))
        if (r.size !in 1..MAX_BYTES || !r.url.startsWith("https://")) throw IOException("неверное описание модели")
        return r.takeIf { it.sha != currentSha }
    }

    /** Скачивает, проверяет хеш и распаковывает. Возвращает файл, который ещё нужно открыть через [Engine.install]. */
    fun download(r: Remote, progress: (Float) -> Unit): File {
        val gz = File(dir, "download.gz")
        try {
            val sha = MessageDigest.getInstance("SHA-1").apply { update("blob ${r.size}\u0000".toByteArray()) }
            val c = open(r.url)
            try {
                DigestInputStream(c.inputStream, sha).use { from -> gz.outputStream().use { copyExactly(from, it, r.size, progress) } }
            } finally {
                c.disconnect()
            }
            if (sha.digest().joinToString("") { "%02x".format(it) } != r.sha) throw IOException("файл повреждён при скачивании")
            val to = asrFile(r.sha)
            writeAtomically(to) { out -> GZIPInputStream(gz.inputStream()).use { it.copyTo(out) } }
            return to
        } finally {
            gz.delete()
        }
    }

    fun copyExactly(from: InputStream, out: OutputStream, size: Long, progress: (Float) -> Unit) {
        val buf = ByteArray(1 shl 16)
        var done = 0L
        while (true) {
            val n = from.read(buf)
            if (n < 0) break
            done += n
            if (done > size) break
            out.write(buf, 0, n)
            progress(done.toFloat() / size)
        }
        if (done != size) throw IOException("файл скачан не полностью")
    }
}

/** Что сказать человеку о неудачной загрузке; системные сообщения приходят на английском. */
fun problem(e: Throwable): String = when (e) {
    is UnknownHostException, is ConnectException -> "нет связи с сервером, проверьте интернет"
    is SocketTimeoutException -> "сервер слишком долго не отвечает"
    else -> e.message?.takeIf { m -> m.any { it in 'а'..'я' } } ?: "ошибка связи, попробуйте ещё раз"
}
