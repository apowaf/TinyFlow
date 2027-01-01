// SPDX-License-Identifier: GPL-3.0-or-later
#include <jni.h>
#include <string.h>
#include "tinyasr.h"
#include "tinylid.h"
#include <stdlib.h>

#define METHOD(name) JNICALL Java_org_tinyflow_TinyAsr_##name
#define MODEL ((tinyasr_models *)(intptr_t)handle)
#define SESSION ((tinyasr_session *)(intptr_t)handle)

static void fail(JNIEnv *env, const char *reason) {
    if (!(*env)->ExceptionCheck(env)) {
        jclass error = (*env)->FindClass(env, "java/lang/IllegalStateException");
        if (error) (*env)->ThrowNew(env, error, reason);
    }
}

JNIEXPORT jlong METHOD(load)(JNIEnv *env, jobject obj, jstring asr, jstring vad, jstring para, jint threads) {
    char error[512] = {0};
    const char *a = (*env)->GetStringUTFChars(env, asr, NULL);
    const char *v = a ? (*env)->GetStringUTFChars(env, vad, NULL) : NULL;
    const char *p = v ? (*env)->GetStringUTFChars(env, para, NULL) : NULL;
    tinyasr_models *model = p ? tinyasr_load_file(a, v, error, sizeof error) : NULL;
    if (model && !tinyasr_set_para_file(model, p, error, sizeof error)) {
        tinyasr_free(model);
        model = NULL;
    }
    if (a) (*env)->ReleaseStringUTFChars(env, asr, a);
    if (v) (*env)->ReleaseStringUTFChars(env, vad, v);
    if (p) (*env)->ReleaseStringUTFChars(env, para, p);
    if (!model) fail(env, error);
    else tinyasr_set_threads(model, threads);
    return (jlong)(intptr_t)model;
}

JNIEXPORT jlong METHOD(start)(JNIEnv *env, jobject obj, jlong handle, jstring lang) {
    char error[512] = {0};
    const char *language = (*env)->GetStringUTFChars(env, lang, NULL);
    if (!language) return 0;
    tinyasr_session *s = tinyasr_session_new(MODEL, language, NULL, 4, 0, error, sizeof error);
    (*env)->ReleaseStringUTFChars(env, lang, language);
    if (!s) fail(env, error);
    return (jlong)(intptr_t)s;
}

// Copy the library-owned UTF-8 before another push invalidates it. JNI strings use modified UTF-8.
static jbyteArray events(JNIEnv *env, const char *json) {
    if (!json) {
        fail(env, "No TinyASR result");
        return NULL;
    }
    jsize n = (jsize)strlen(json);
    jbyteArray bytes = (*env)->NewByteArray(env, n);
    if (bytes) (*env)->SetByteArrayRegion(env, bytes, 0, n, (const jbyte *)json);
    return bytes;
}

JNIEXPORT jbyteArray METHOD(push)(JNIEnv *env, jobject obj, jlong handle, jshortArray pcm, jint n) {
    jshort input[1600];
    float samples[1600];
    if (n <= 0 || n > 1600 || n > (*env)->GetArrayLength(env, pcm)) {
        fail(env, "Invalid PCM chunk");
        return NULL;
    }
    (*env)->GetShortArrayRegion(env, pcm, 0, n, input);
    if ((*env)->ExceptionCheck(env)) return NULL;
    for (int i = 0; i < n; i++) samples[i] = input[i] / 32768.0f;
    return events(env, tinyasr_session_push(SESSION, samples, (size_t)n));
}

JNIEXPORT jbyteArray METHOD(finish)(JNIEnv *env, jobject obj, jlong handle) {
    return events(env, tinyasr_session_finish(SESSION));
}

JNIEXPORT void METHOD(end)(JNIEnv *env, jobject obj, jlong handle) {
    tinyasr_session_free(SESSION);
}

JNIEXPORT void METHOD(unload)(JNIEnv *env, jobject obj, jlong handle) {
    tinyasr_free(MODEL);
}

#define DETECTOR ((TinylidModel *)(intptr_t)handle)

JNIEXPORT jlong METHOD(detector)(JNIEnv *env, jobject obj, jbyteArray weights, jbyteArray vad, jint threads) {
    jbyte *w = (*env)->GetByteArrayElements(env, weights, NULL);
    if (!w) return 0;
    TinylidModel *lid = tinylid_load((uint8_t *)w, (*env)->GetArrayLength(env, weights));
    (*env)->ReleaseByteArrayElements(env, weights, w, JNI_ABORT);
    if (!lid) return 0;
    jbyte *v = (*env)->GetByteArrayElements(env, vad, NULL);
    int ok = v && tinylid_set_vad(lid, (uint8_t *)v, (*env)->GetArrayLength(env, vad)) == 0;
    if (v) (*env)->ReleaseByteArrayElements(env, vad, v, JNI_ABORT);
    if (!ok) {
        tinylid_free(lid);
        return 0;
    }
    tinylid_set_threads(lid, threads);
    return (jlong)(intptr_t)lid;
}

JNIEXPORT jstring METHOD(detect)(JNIEnv *env, jobject obj, jlong handle, jshortArray pcm,
                                jstring options, jfloatArray score) {
    jsize n = (*env)->GetArrayLength(env, pcm);
    if (n < 4000 || n > 64000 || (*env)->GetArrayLength(env, score) != 1) return NULL;
    float *audio = malloc(n * sizeof(float));
    if (!audio) return NULL;
    jshort *samples = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (!samples) { free(audio); return NULL; }
    for (int i = 0; i < n; ++i) audio[i] = samples[i] / 32768.0f;
    (*env)->ReleaseShortArrayElements(env, pcm, samples, JNI_ABORT);
    const char *codes = (*env)->GetStringUTFChars(env, options, NULL);
    char language[32];
    float probability = 0;
    int result = codes ? tinylid_detect(DETECTOR, audio, n, codes, language, sizeof language, &probability) : 0;
    if (codes) (*env)->ReleaseStringUTFChars(env, options, codes);
    free(audio);
    if (result != 1) return NULL;
    (*env)->SetFloatArrayRegion(env, score, 0, 1, &probability);
    return (*env)->NewStringUTF(env, language);
}

JNIEXPORT void METHOD(freeDetector)(JNIEnv *env, jobject obj, jlong handle) {
    tinylid_free(DETECTOR);
}
