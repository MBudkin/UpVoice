package app.upvoice

/** C API tinyasr (native/glue.c). Все вызовы идут из одного потока, см. [Engine]. */
object Native {
    init { System.loadLibrary("upvoice") }
    @JvmStatic external fun load(asr: String, vad: String, para: String): Long
    @JvmStatic external fun free(models: Long)
    @JvmStatic external fun sessionNew(models: Long, lang: String): Long
    @JvmStatic external fun push(session: Long, pcm: FloatArray, n: Int): ByteArray
    @JvmStatic external fun finish(session: Long): ByteArray
    @JvmStatic external fun sessionFree(session: Long)
    @JvmStatic external fun fileNew(models: Long, lang: String): Long
    @JvmStatic external fun filePush(file: Long, pcm: FloatArray, n: Int)
    @JvmStatic external fun fileFinish(file: Long)
    /** Следующий готовый кусок (массив слов) или null, если нужен ещё звук либо запись кончилась. */
    @JvmStatic external fun fileNext(file: Long): ByteArray?
    /** Сколько секунд уже распознано. */
    @JvmStatic external fun filePosition(file: Long): Float
    @JvmStatic external fun fileFree(file: Long)
}
