package app.upvoice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Один кусок диктовки, до паузы: микрофон -> tinyasr -> текст. Методы и события живут в главном потоке. Запись начинается сразу, даже
 * если модель ещё загружается: звук копится и распознаётся, как только она готова.
 */
class Dictation(lang: Lang, private val listener: Listener) {
    interface Listener {
        fun onText(text: String)
        /** Громкость 0..1, ~20 раз в секунду. */
        fun onLevel(level: Float)
        /** Запись закончена, идёт последний проход распознавания. */
        fun onFinishing()
        /** Человек договорил и уже пару секунд молчит. Приходит повторно, пока тишина длится. */
        fun onQuiet()
        /** Конец: [text] может быть пустым, если речи не было. После [cancel] не вызывается. */
        fun onDone(text: String)
        fun onError(message: String)
    }

    var lang = lang
        private set
    private val main = Handler(Looper.getMainLooper())
    private val audio = App.instance.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).build()).build()

    /** Вся запись: нужна, чтобы распознать её заново при смене языка. */
    private val chunks = ArrayList<ShortArray>()
    @Volatile private var stopping = false
    @Volatile private var over = false
    private var lastTextAt = SystemClock.uptimeMillis()
    private var latest = ""

    // только поток Engine
    private var session = 0L
    private var fed = 0
    private var transcript = Transcript()
    private val floats = FloatArray(CHUNK)

    fun start() {
        audio.requestAudioFocus(focus)
        Thread(::record, "mic").start()
        val first = lang
        onEngine { reopen(first) }
    }

    /** Распознаёт уже сказанное заново на другом языке и продолжает на нём. */
    fun changeLang(to: Lang) {
        if (over || stopping) return
        lang = to
        lastTextAt = SystemClock.uptimeMillis()
        onEngine { reopen(to); pump() }
    }

    /** Закончить и отдать текст в [Listener.onDone]. */
    fun stop() {
        if (over || stopping) return
        stopping = true
        listener.onFinishing()
    }

    fun cancel() {
        if (over) return
        end()
        Engine.post(::close)
    }

    private fun end() {
        over = true
        audio.abandonAudioFocusRequest(focus)
    }

    private fun fail(message: String) = main.post {
        if (over) return@post
        end()
        Engine.post(::close)
        listener.onError(message)
    }

    private fun onEngine(task: () -> Unit) = Engine.post {
        if (over) return@post
        try {
            task()
        } catch (e: Throwable) {
            Log.e("UpVoice", "recognition", e)
            fail("Не удалось распознать: ${e.message}")
        }
    }

    // ---- поток Engine ----

    private fun close() {
        if (session != 0L) Engine.closeSession(session)
        session = 0L
    }

    private fun reopen(l: Lang) {
        close()
        session = Engine.openSession(l)
        transcript = Transcript()
        fed = 0
    }

    private fun pump() {
        while (!over) {
            val c = synchronized(chunks) { chunks.getOrNull(fed) } ?: return
            fed++
            for (i in c.indices) floats[i] = c[i] / 32768f
            if (transcript.apply(String(Native.push(session, floats, c.size)))) {
                val t = transcript.text
                main.post {
                    if (over) return@post
                    latest = t
                    lastTextAt = SystemClock.uptimeMillis()
                    listener.onText(t)
                }
            }
        }
    }

    private fun finish() {
        pump()
        transcript.apply(String(Native.finish(session)))
        close()
        val t = finalText(transcript.text)
        main.post {
            if (over) return@post
            end()
            listener.onDone(t)
        }
    }

    // ---- поток микрофона ----

    @SuppressLint("MissingPermission") // разрешение проверяет canRecord() до start()
    private fun record() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION).setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(min, RATE)).build().apply { startRecording() }
        } catch (e: Exception) {
            Log.e("UpVoice", "mic", e)
            fail("Микрофон недоступен")
            return
        }
        try {
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                fail("Микрофон занят другим приложением")
                return
            }
            var tail = TAIL_CHUNKS
            var total = 0
            while (!over && tail > 0) {
                val buf = ShortArray(CHUNK)
                val n = rec.read(buf, 0, CHUNK)
                if (n < 0) {
                    fail("Микрофон отключился")
                    return
                }
                if (n > 0) {
                    synchronized(chunks) { chunks.add(if (n == CHUNK) buf else buf.copyOf(n)) }
                    onEngine(::pump)
                    total += n
                }
                if (total % (CHUNK * 10) == 0 && silenced(rec)) {
                    fail("Система отключила микрофон для UpVoice")
                    return
                }
                val level = level(buf, n)
                val full = total >= MAX_SECONDS * RATE
                main.post { tick(level, full) }
                if (stopping) tail-- // конец последнего слова ещё в пути
            }
        } finally {
            rec.release()
        }
        onEngine(::finish)
    }

    /** Система отдаёт тишину вместо звука, например во время звонка. Сама проверка не должна мешать записи. */
    private fun silenced(rec: AudioRecord) = Build.VERSION.SDK_INT >= 29 &&
        runCatching { rec.activeRecordingConfiguration?.isClientSilenced }.getOrNull() == true

    private fun tick(level: Float, full: Boolean) {
        if (over || stopping) return
        listener.onLevel(level)
        val quiet = SystemClock.uptimeMillis() - lastTextAt
        if (full || quiet > IDLE_MS) stop() else if (latest.isNotEmpty() && quiet > QUIET_MS) listener.onQuiet()
    }

    private fun level(b: ShortArray, n: Int): Float {
        if (n <= 0) return 0f
        var s = 0.0
        for (i in 0 until n) s += b[i].toDouble() * b[i]
        val db = 20 * log10(sqrt(s / n) / 32768 + 1e-6)
        return ((db + 60) / 45).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        private const val RATE = 16_000
        private const val CHUNK = RATE / 20
        private const val TAIL_CHUNKS = 4
        private const val MAX_SECONDS = 600
        private const val IDLE_MS = 45_000L
        private const val QUIET_MS = 2_500L

        fun canRecord(c: Context) = c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
}
