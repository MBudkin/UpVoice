// JNI-прослойка между Kotlin (app.upvoice.Native) и C API tinyasr.
#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include "tinyasr.h"

static double now_s(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (double)t.tv_sec + (double)t.tv_nsec * 1e-9;
}

// Закрепляет текущий поток на быстрых ядрах (рецепт из tinyasr.h); возвращает их число, 0 - неизвестно.
static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE], n = 0, max = 0, big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++)
        if (max > 0 && cap[i] * 10 >= max * 9) { CPU_SET(i, &set); big++; }
    if (big > 0) sched_setaffinity(0, sizeof set, &set);
    return big;
}

static void throw_msg(JNIEnv *env, const char *msg) {
    jclass c = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (c != NULL) (*env)->ThrowNew(env, c, msg);
}

// NewStringUTF ждёт "modified UTF-8" и ломается на символах вне BMP, поэтому наружу отдаются байты.
static jbyteArray bytes_of(JNIEnv *env, const char *s) {
    if (s == NULL) s = "[]";
    jsize n = (jsize)strlen(s);
    jbyteArray a = (*env)->NewByteArray(env, n);
    if (a != NULL) (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *)s);
    return a;
}

JNIEXPORT jlong JNICALL Java_app_upvoice_Native_load(JNIEnv *env, jclass cls, jstring asr, jstring vad, jstring para) {
    (void)cls;
    char err[512] = "";
    const char *a = (*env)->GetStringUTFChars(env, asr, NULL);
    const char *v = (*env)->GetStringUTFChars(env, vad, NULL);
    const char *p = (*env)->GetStringUTFChars(env, para, NULL);
    tinyasr_models *m = NULL;
    if (a != NULL && v != NULL && p != NULL) {
        m = tinyasr_load_file(a, v, err, sizeof err);
        if (m != NULL) {
            tinyasr_set_para_file(m, p, err, sizeof err);  // без абзацев тоже можно работать
            int big = pin_to_big_cores();
            tinyasr_set_threads(m, big > 4 ? 4 : big > 0 ? (uint32_t)big : 1);
        }
    }
    if (a != NULL) (*env)->ReleaseStringUTFChars(env, asr, a);
    if (v != NULL) (*env)->ReleaseStringUTFChars(env, vad, v);
    if (p != NULL) (*env)->ReleaseStringUTFChars(env, para, p);
    if (m == NULL && !(*env)->ExceptionCheck(env)) throw_msg(env, err[0] ? err : "model load failed");
    return (jlong)(intptr_t)m;
}

JNIEXPORT void JNICALL Java_app_upvoice_Native_free(JNIEnv *env, jclass cls, jlong m) {
    (void)env; (void)cls;
    tinyasr_free((tinyasr_models *)(intptr_t)m);
}

JNIEXPORT jlong JNICALL Java_app_upvoice_Native_sessionNew(JNIEnv *env, jclass cls, jlong m, jstring lang) {
    (void)cls;
    char err[512] = "";
    const char *l = (*env)->GetStringUTFChars(env, lang, NULL);
    if (l == NULL) return 0;
    tinyasr_session *s = tinyasr_session_new((const tinyasr_models *)(intptr_t)m, l, now_s, 0, 0, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, lang, l);
    if (s == NULL) throw_msg(env, err[0] ? err : "session failed");
    return (jlong)(intptr_t)s;
}

JNIEXPORT jbyteArray JNICALL Java_app_upvoice_Native_push(JNIEnv *env, jclass cls, jlong s, jfloatArray pcm, jint n) {
    (void)cls;
    jfloat *p = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (p == NULL) return NULL;
    const char *r = tinyasr_session_push((tinyasr_session *)(intptr_t)s, p, (size_t)n);
    (*env)->ReleaseFloatArrayElements(env, pcm, p, JNI_ABORT);
    return bytes_of(env, r);
}

JNIEXPORT jbyteArray JNICALL Java_app_upvoice_Native_finish(JNIEnv *env, jclass cls, jlong s) {
    (void)cls;
    return bytes_of(env, tinyasr_session_finish((tinyasr_session *)(intptr_t)s));
}

JNIEXPORT void JNICALL Java_app_upvoice_Native_sessionFree(JNIEnv *env, jclass cls, jlong s) {
    (void)env; (void)cls;
    tinyasr_session_free((tinyasr_session *)(intptr_t)s);
}

// ---- готовая запись целиком: распознаётся с полным контекстом, точнее, чем живая речь ----

JNIEXPORT jlong JNICALL Java_app_upvoice_Native_fileNew(JNIEnv *env, jclass cls, jlong m, jstring lang) {
    (void)cls;
    char err[512] = "";
    const char *l = (*env)->GetStringUTFChars(env, lang, NULL);
    if (l == NULL) return 0;
    tinyasr_file *f = tinyasr_file_new((const tinyasr_models *)(intptr_t)m, l, 0, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, lang, l);
    if (f == NULL) throw_msg(env, err[0] ? err : "file failed");
    return (jlong)(intptr_t)f;
}

JNIEXPORT void JNICALL Java_app_upvoice_Native_filePush(JNIEnv *env, jclass cls, jlong f, jfloatArray pcm, jint n) {
    (void)cls;
    jfloat *p = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (p == NULL) return;
    tinyasr_file_push((tinyasr_file *)(intptr_t)f, p, (size_t)n);
    (*env)->ReleaseFloatArrayElements(env, pcm, p, JNI_ABORT);
}

JNIEXPORT void JNICALL Java_app_upvoice_Native_fileFinish(JNIEnv *env, jclass cls, jlong f) {
    (void)env; (void)cls;
    tinyasr_file_finish((tinyasr_file *)(intptr_t)f);
}

JNIEXPORT jbyteArray JNICALL Java_app_upvoice_Native_fileNext(JNIEnv *env, jclass cls, jlong f) {
    (void)cls;
    const char *r = tinyasr_file_next((tinyasr_file *)(intptr_t)f);
    return r == NULL ? NULL : bytes_of(env, r);
}

JNIEXPORT jfloat JNICALL Java_app_upvoice_Native_filePosition(JNIEnv *env, jclass cls, jlong f) {
    (void)env; (void)cls;
    return tinyasr_file_position((const tinyasr_file *)(intptr_t)f);
}

JNIEXPORT void JNICALL Java_app_upvoice_Native_fileFree(JNIEnv *env, jclass cls, jlong f) {
    (void)env; (void)cls;
    tinyasr_file_free((tinyasr_file *)(intptr_t)f);
}
