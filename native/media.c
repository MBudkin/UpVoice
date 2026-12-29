// Достаёт звук из аудио- или видеофайла: FFmpeg (только звуковые декодеры) -> 16 кГц, моно, float.
// Работает в отдельном изолированном процессе (DecodeService): файлы приходят от чужих людей.
//
// В выходной дескриптор пишутся записи: тип (1 байт), длина (int32 LE), данные.
//   'D' длительность в мс (int32, 0: неизвестна)   'P' звук (float LE)   'E' ошибка "код:подробности"   'Z' конец
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>
#ifdef _WIN32
#include <io.h>
#define lseek64 _lseeki64
static int pread64(int fd, void *buf, unsigned n, int64_t at) { return _lseeki64(fd, at, SEEK_SET) < 0 ? -1 : _read(fd, buf, n); }
#endif

#define RATE 16000
#define CHUNK 8000

typedef struct {
    int in, out;
    int64_t at; // своё место в файле: дескриптор общий с приложением, а оно может начать расшифровку заново
    int read_error;
    AVIOContext *io;
    AVFormatContext *fmt;
    AVCodecContext *dec;
    SwrContext *swr;
    AVFrame *frame;
    AVPacket *pkt;
    // из какого формата сейчас настроен swr
    int rate, format;
    AVChannelLayout layout;
    float buf[CHUNK];
    int64_t samples;
} Job;

static int write_all(int fd, const void *data, size_t n) {
    const char *p = data;
    while (n > 0) {
        int k = (int)write(fd, p, n > 1 << 20 ? 1 << 20 : n);
        if (k < 0 && errno == EINTR) continue;
        if (k <= 0) return -1;
        p += k;
        n -= (size_t)k;
    }
    return 0;
}

static int record(Job *j, char type, const void *data, int32_t n) {
    char head[5] = {type, (char)n, (char)(n >> 8), (char)(n >> 16), (char)(n >> 24)};
    return write_all(j->out, head, sizeof head) < 0 || write_all(j->out, data, (size_t)n) < 0 ? -1 : 0;
}

static void fail(Job *j, const char *code, const char *about) {
    char s[256];
    snprintf(s, sizeof s, "%s:%s", code, about != NULL ? about : "");
    record(j, 'E', s, (int32_t)strlen(s));
}

static int io_read(void *opaque, uint8_t *buf, int n) {
    Job *j = opaque;
    int k;
    do k = (int)pread64(j->in, buf, (unsigned)n, j->at); while (k < 0 && errno == EINTR);
    if (k < 0) {
        j->read_error = errno;
        return AVERROR(errno);
    }
    j->at += k;
    return k == 0 ? AVERROR_EOF : k;
}

static int64_t io_seek(void *opaque, int64_t at, int whence) {
    Job *j = opaque;
    int64_t end = lseek64(j->in, 0, SEEK_END);
    if (end < 0) return AVERROR(errno);
    if (whence & AVSEEK_SIZE) return end;
    whence &= ~AVSEEK_FORCE;
    int64_t to = at + (whence == SEEK_CUR ? j->at : whence == SEEK_END ? end : 0);
    return to < 0 ? AVERROR(EINVAL) : (j->at = to);
}

// Настраивает swr под кадр; формат может смениться посреди файла.
static int tune(Job *j, const AVFrame *f) {
    if (j->swr != NULL && j->rate == f->sample_rate && j->format == f->format && av_channel_layout_compare(&j->layout, &f->ch_layout) == 0) return 0;
    swr_free(&j->swr);
    av_channel_layout_uninit(&j->layout);
    if (av_channel_layout_copy(&j->layout, &f->ch_layout) < 0) return -1;
    j->rate = f->sample_rate;
    j->format = f->format;
    AVChannelLayout from = {0}, mono = AV_CHANNEL_LAYOUT_MONO;
    if (f->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC) av_channel_layout_default(&from, f->ch_layout.nb_channels);
    else if (av_channel_layout_copy(&from, &f->ch_layout) < 0) return -1;
    int r = swr_alloc_set_opts2(&j->swr, &mono, AV_SAMPLE_FMT_FLT, RATE, &from, f->format, f->sample_rate, 0, NULL);
    if (r >= 0) {
        av_opt_set_double(j->swr, "rematrix_maxval", 1.0, 0); // иначе громкое стерео перегрузится при сложении
        r = swr_init(j->swr);
    }
    av_channel_layout_uninit(&from);
    if (r < 0) swr_free(&j->swr);
    return r;
}

// Пишет всё, что накопил swr; f == NULL: конец.
static int convert(Job *j, const AVFrame *f) {
    if (j->swr == NULL) return 0;
    const uint8_t **in = f != NULL ? (const uint8_t **)f->extended_data : NULL;
    int n = f != NULL ? f->nb_samples : 0;
    for (;;) {
        uint8_t *out = (uint8_t *)j->buf;
        int k = swr_convert(j->swr, &out, CHUNK, in, n);
        if (k <= 0) return 0; // испорченный кадр пропускаем
        if (record(j, 'P', j->buf, k * (int32_t)sizeof(float)) < 0) return -1;
        j->samples += k;
        if (k < CHUNK) return 0;
        in = NULL;
        n = 0;
        if (f != NULL && swr_get_out_samples(j->swr, 0) < CHUNK) return 0; // остаток выйдет со следующим кадром
    }
}

static int drain(Job *j) {
    while (avcodec_receive_frame(j->dec, j->frame) >= 0) {
        int gone = 0;
        if (j->frame->sample_rate > 0 && j->frame->ch_layout.nb_channels > 0 && tune(j, j->frame) >= 0) gone = convert(j, j->frame) < 0;
        av_frame_unref(j->frame);
        if (gone) return -1;
    }
    return 0;
}

// Дорожка, для которой есть декодер. У iPhone рядом с обычной бывает пространственная, её пропускаем.
static int pick(Job *j) {
    int best = av_find_best_stream(j->fmt, AVMEDIA_TYPE_AUDIO, -1, -1, NULL, 0);
    if (best >= 0 && avcodec_find_decoder(j->fmt->streams[best]->codecpar->codec_id) != NULL) return best;
    for (unsigned i = 0; i < j->fmt->nb_streams; i++) {
        const AVCodecParameters *p = j->fmt->streams[i]->codecpar;
        if (p->codec_type == AVMEDIA_TYPE_AUDIO && avcodec_find_decoder(p->codec_id) != NULL) return (int)i;
    }
    if (best >= 0) fail(j, "codec", avcodec_get_name(j->fmt->streams[best]->codecpar->codec_id));
    else fail(j, "noaudio", NULL);
    return -1;
}

static void run(Job *j) {
    uint8_t *buf = av_malloc(1 << 16);
    j->io = buf != NULL ? avio_alloc_context(buf, 1 << 16, 0, j, io_read, NULL, io_seek) : NULL;
    j->fmt = avformat_alloc_context();
    j->frame = av_frame_alloc();
    j->pkt = av_packet_alloc();
    if (j->io == NULL) av_free(buf);
    if (j->io == NULL || j->fmt == NULL || j->frame == NULL || j->pkt == NULL) return fail(j, "memory", NULL);
    j->fmt->pb = j->io;
    j->fmt->flags |= AVFMT_FLAG_CUSTOM_IO;
    if (avformat_open_input(&j->fmt, NULL, NULL, NULL) < 0) return fail(j, j->read_error ? "read" : "format", j->read_error ? strerror(j->read_error) : NULL);
    // картинку не разбираем и по возможности даже не читаем
    for (unsigned i = 0; i < j->fmt->nb_streams; i++)
        if (j->fmt->streams[i]->codecpar->codec_type != AVMEDIA_TYPE_AUDIO) j->fmt->streams[i]->discard = AVDISCARD_ALL;
    avformat_find_stream_info(j->fmt, NULL);
    int at = pick(j);
    if (at < 0) return;
    AVStream *st = j->fmt->streams[at];
    for (unsigned i = 0; i < j->fmt->nb_streams; i++) j->fmt->streams[i]->discard = (int)i == at ? AVDISCARD_DEFAULT : AVDISCARD_ALL;

    const AVCodec *codec = avcodec_find_decoder(st->codecpar->codec_id);
    j->dec = avcodec_alloc_context3(codec);
    if (j->dec == NULL || avcodec_parameters_to_context(j->dec, st->codecpar) < 0) return fail(j, "memory", NULL);
    j->dec->pkt_timebase = st->time_base;
    if (avcodec_open2(j->dec, codec, NULL) < 0) return fail(j, "codec", codec->name);

    double s = st->duration > 0 ? (double)st->duration * av_q2d(st->time_base) : j->fmt->duration > 0 ? (double)j->fmt->duration / AV_TIME_BASE : 0;
    int32_t ms = s > 0 && s < 2e6 ? (int32_t)(s * 1000) : 0;
    if (record(j, 'D', &ms, sizeof ms) < 0) return;

    int r;
    while ((r = av_read_frame(j->fmt, j->pkt)) >= 0) {
        int gone = 0;
        if (j->pkt->stream_index == at) {
            // битый пакет пропускаем: остальная запись всё равно полезна
            if (avcodec_send_packet(j->dec, j->pkt) >= 0) gone = drain(j) < 0;
        }
        av_packet_unref(j->pkt);
        if (gone) return; // приложение закрыло канал: отмена
    }
    avcodec_send_packet(j->dec, NULL);
    if (drain(j) < 0 || convert(j, NULL) < 0) return;
    if (j->read_error) return fail(j, "read", strerror(j->read_error));
    if (j->samples == 0 || r != AVERROR_EOF) return fail(j, "damaged", NULL); // что успели прочитать, уже отдано
    record(j, 'Z', NULL, 0);
}

// Дескрипторы остаются открытыми, их закрывает вызвавший.
void media_decode(int in, int out) {
    Job j;
    memset(&j, 0, sizeof j);
    j.in = in;
    j.out = out;
    av_log_set_level(AV_LOG_QUIET);
#ifndef _WIN32
    signal(SIGPIPE, SIG_IGN);
#endif
    run(&j);
    swr_free(&j.swr);
    av_channel_layout_uninit(&j.layout);
    avcodec_free_context(&j.dec);
    av_frame_free(&j.frame);
    av_packet_free(&j.pkt);
    avformat_close_input(&j.fmt);
    if (j.io != NULL) av_freep(&j.io->buffer);
    avio_context_free(&j.io);
}

#ifndef MEDIA_TEST
#include <jni.h>
JNIEXPORT void JNICALL Java_app_upvoice_Media_decode(JNIEnv *env, jclass cls, jint in, jint out) {
    (void)env; (void)cls;
    media_decode(in, out);
}
#endif
