package app.upvoice

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** native/media.c: FFmpeg со звуковыми декодерами. */
object Media {
    init { System.loadLibrary("media") }
    @JvmStatic external fun decode(input: Int, output: Int)
}

/**
 * Разбирает присланные файлы в изолированном процессе: у него нет ни сети, ни файлов, ни разрешений приложения. Если
 * файл испорчен или подделан, пострадает только этот процесс.
 */
class DecodeService : Service() {
    override fun onBind(intent: Intent) = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != DECODE) return super.onTransact(code, data, reply, flags)
            val input = ParcelFileDescriptor.CREATOR.createFromParcel(data)
            val output = ParcelFileDescriptor.CREATOR.createFromParcel(data)
            thread(name = "decode") { input.use { i -> output.use { o -> Media.decode(i.fd, o.fd) } } }
            return true
        }
    }

    companion object {
        private const val DECODE = IBinder.FIRST_CALL_TRANSACTION

        /** Начинает разбор [file] и возвращает поток записей (формат описан в media.c). Не главный поток. */
        fun decode(c: Context, file: ParcelFileDescriptor): InputStream {
            val ready = CompletableFuture<IBinder>()
            val link = object : ServiceConnection {
                override fun onServiceConnected(n: ComponentName, b: IBinder) { ready.complete(b) }
                override fun onServiceDisconnected(n: ComponentName) = Unit
            }
            c.bindService(Intent(c, DecodeService::class.java), link, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
            try {
                val service = ready.get(20, TimeUnit.SECONDS)
                val (from, to) = ParcelFileDescriptor.createPipe()
                val data = Parcel.obtain()
                try {
                    file.writeToParcel(data, 0)
                    to.writeToParcel(data, 0)
                    // система может не отдать чужой файл изолированному процессу уже здесь
                    if (!service.transact(DECODE, data, null, IBinder.FLAG_ONEWAY)) throw IOException("transact")
                } catch (e: Exception) {
                    from.close()
                    throw e
                } finally {
                    data.recycle()
                    to.close() // иначе не увидим конец, если процесс упадёт
                }
                return object : FilterInputStream(ParcelFileDescriptor.AutoCloseInputStream(from)) {
                    private var open = true
                    override fun close() {
                        super.close()
                        if (open) c.unbindService(link)
                        open = false
                    }
                }
            } catch (e: Exception) {
                c.unbindService(link)
                throw IOException("Не удалось запустить разбор файла", e)
            }
        }
    }
}
