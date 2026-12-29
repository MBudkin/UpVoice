package app.upvoice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.util.Log
import org.json.JSONArray
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** Расшифровка одного файла: звук из [DecodeService] -> tinyasr -> текст. События приходят в главном потоке. */
class FileJob(private val c: Context, private val file: ParcelFileDescriptor, private val lang: Lang, private val listener: Listener) {
    interface Listener {
        fun onProgress()
        /** [error] null: успех. После [cancel] не вызывается. */
        fun onEnd(error: String?)
    }

    /** Доля готового 0..1 или null, если длина записи неизвестна. */
    @Volatile var progress: Float? = 0f
        private set
    /** Сколько секунд записи распознано. */
    @Volatile var seconds = 0f
        private set
    @Volatile var text = ""
        private set

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cancelled = false
    @Volatile private var input: InputStream? = null

    private class Failure(val code: String, val about: String) : IOException()

    fun start() {
        thread(name = "file") {
            val error = try {
                work()
                null
            } catch (e: Throwable) {
                if (!cancelled) Log.e("UpVoice", "file", e)
                explain(e)
            }
            main.post { if (!cancelled) listener.onEnd(error) }
        }
    }

    fun cancel() {
        cancelled = true
        input?.let { i -> thread { runCatching { i.close() } } }
    }

    private fun work() {
        try {
            return transcribe(file)
        } catch (e: Failure) {
            if (e.code != "read" || cancelled) throw e
        }
        // изолированному процессу этот файл читать не дали: через временную копию
        val copy = File.createTempFile("input", null, c.cacheDir)
        try {
            copy.outputStream().use { to ->
                val buf = ByteArray(1 shl 16)
                var at = 0L // своё место: дескриптор общий, его может читать и прошлая попытка
                while (!cancelled) {
                    val n = Os.pread(file.fileDescriptor, buf, 0, buf.size, at)
                    if (n <= 0) break
                    to.write(buf, 0, n)
                    at += n
                }
            }
            if (!cancelled) ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY).use(::transcribe)
        } finally {
            copy.delete()
        }
    }

    private fun transcribe(from: ParcelFileDescriptor) {
        val words = Transcript()
        val id = Engine.call { Engine.openFile(lang) }
        try {
            // если речь начинается с первой же миллисекунды, модель иногда теряет первое слово
            push(id, FloatArray(LEAD), LEAD)
            val records = try { decode(c, from) } catch (e: IOException) { Log.w("UpVoice", "decode", e); throw Failure("read", "") }
            DataInputStream(records.buffered(1 shl 16)).use { stream ->
                input = stream
                var total = 0f
                val pcm = FloatArray(16_000) // по секунде: реже переключаемся между потоками
                var filled = 0
                /** Дораспознаёт то, что уже прочитано: и у оборванного файла начало полезно. */
                fun finish() {
                    push(id, pcm, filled)
                    Engine.call { Native.fileFinish(id) }
                    drain(id, words, total)
                    text = finalText(text)
                }
                while (!cancelled) {
                    val type = stream.read().toChar()
                    val size = if (type in "DPEZ") Integer.reverseBytes(stream.readInt()) else -1
                    // запись пришла из процесса, который разбирает чужой файл: на слово ему не верим
                    if (size !in 0..MAX_RECORD || type == 'D' && size != 4) { finish(); throw Failure("damaged", "") }
                    val bytes = ByteArray(size).also(stream::readFully)
                    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    when (type) {
                        'D' -> { total = data.getInt() / 1000f; progress = if (total > 0) 0f else null }
                        'P' -> {
                            val got = data.asFloatBuffer()
                            while (got.hasRemaining()) {
                                val x = got.get()
                                pcm[filled++] = if (x.isNaN()) 0f else x.coerceIn(-1f, 1f)
                                if (filled == pcm.size) { push(id, pcm, filled); filled = 0; drain(id, words, total) }
                            }
                        }
                        'E' -> {
                            finish()
                            throw String(bytes).split(':', limit = 2).let { Failure(it[0], it.getOrElse(1) { "" }) }
                        }
                        'Z' -> {
                            finish()
                            if (text.isEmpty() && !cancelled) throw Failure("silence", "")
                            return
                        }
                    }
                }
            }
        } finally {
            Engine.post { Engine.closeFile(id) }
        }
    }

    private fun push(id: Long, pcm: FloatArray, n: Int) = Engine.call { Native.filePush(id, pcm, n) }

    private var shown = 0L

    private fun drain(id: Long, words: Transcript, total: Float) {
        while (!cancelled) {
            val piece = Engine.call { Native.fileNext(id) }
            seconds = maxOf(0f, Engine.call { Native.filePosition(id) } - LEAD / 16_000f)
            if (total > 0) progress = (seconds / total).coerceIn(0f, 1f)
            if (piece != null) {
                words.add(JSONArray(String(piece)))
                text = words.text
            }
            val now = SystemClock.uptimeMillis()
            if (piece != null || now - shown > 500) {
                shown = now
                main.post { if (!cancelled) listener.onProgress() }
            }
            if (piece == null) return
        }
    }

    private fun explain(e: Throwable) = when (e) {
        is Failure -> when (e.code) {
            "format" -> "Формат не поддерживается, или файл повреждён."
            "noaudio" -> "В этом файле нет звука."
            "codec" -> "Звук записан в формате ${e.about}, приложение его не поддерживает."
            "silence" -> "Не удалось распознать речь. Проверьте, правильно ли выбран язык."
            "read" -> "Не удалось прочитать файл."
            else -> "Файл повреждён или записан не до конца."
        }
        is EOFException -> "Файл повреждён или записан не до конца."
        else -> "Не удалось расшифровать: ${e.message ?: e.javaClass.simpleName}"
    }

    companion object {
        private const val MAX_RECORD = 1 shl 20
        private const val LEAD = 8_000 // 0,5 с тишины

        /** Подменяется в проверках, где нет изолированного процесса. */
        var decode: (Context, ParcelFileDescriptor) -> InputStream = DecodeService::decode
    }
}
