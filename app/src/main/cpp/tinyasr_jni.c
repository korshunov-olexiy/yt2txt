#define _GNU_SOURCE
#include <jni.h>
#include <android/log.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "tinyasr.h"
#include "tinylid.h"

#define LOG_TAG "Yt2TxtTinyAsr"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max_cap = 0;
    int big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max_cap) max_cap = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (max_cap > 0 && cap[i] * 10 >= max_cap * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) {
        sched_setaffinity(0, sizeof(set), &set);
    }
    return big;
}

static uint8_t *read_file_bytes(const char *path, size_t *out_len) {
    *out_len = 0;
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) {
        fclose(f);
        return NULL;
    }
    long len = ftell(f);
    if (len <= 0 || len > 32 * 1024 * 1024) {
        fclose(f);
        return NULL;
    }
    rewind(f);
    uint8_t *buf = (uint8_t *)malloc((size_t)len);
    if (!buf) {
        fclose(f);
        return NULL;
    }
    if (fread(buf, 1, (size_t)len, f) != (size_t)len) {
        free(buf);
        fclose(f);
        return NULL;
    }
    fclose(f);
    *out_len = (size_t)len;
    return buf;
}

static jboolean check_cancelled(JNIEnv *env, jobject callback, jmethodID mid_cancelled) {
    if (!callback || !mid_cancelled) return JNI_FALSE;
    jboolean res = (*env)->CallBooleanMethod(env, callback, mid_cancelled);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return JNI_TRUE;
    }
    return res;
}

JNIEXPORT jint JNICALL
Java_com_yt2txt_app_asr_TinyAsrNative_nativeVersion(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jstring JNICALL
Java_com_yt2txt_app_asr_TinyAsrNative_nativeDetectLanguage(
    JNIEnv *env,
    jclass clazz,
    jstring jLidPath,
    jstring jVadPath,
    jstring jPcmPath,
    jint requestedThreads,
    jobject callback
) {
    (void)clazz;
    const char *lid_path = (*env)->GetStringUTFChars(env, jLidPath, NULL);
    const char *vad_path = (*env)->GetStringUTFChars(env, jVadPath, NULL);
    const char *pcm_path = (*env)->GetStringUTFChars(env, jPcmPath, NULL);

    uint8_t *lid_bytes = NULL;
    uint8_t *vad_bytes = NULL;
    TinylidModel *lid = NULL;
    FILE *pcm_file = NULL;
    int16_t *raw_buf = NULL;
    float *float_buf = NULL;
    char result_buf[256];
    snprintf(result_buf, sizeof(result_buf), "ERR:internal");

    jmethodID mid_cancelled = NULL;
    if (callback != NULL) {
        jclass cb_cls = (*env)->GetObjectClass(env, callback);
        if (cb_cls != NULL) {
            mid_cancelled = (*env)->GetMethodID(env, cb_cls, "isCancelled", "()Z");
            (*env)->DeleteLocalRef(env, cb_cls);
        }
    }

    if (!lid_path || !vad_path || !pcm_path) {
        snprintf(result_buf, sizeof(result_buf), "ERR:null_path");
        goto cleanup;
    }

    size_t lid_len = 0;
    lid_bytes = read_file_bytes(lid_path, &lid_len);
    if (!lid_bytes) {
        snprintf(result_buf, sizeof(result_buf), "ERR:read_tinylid");
        goto cleanup;
    }
    lid = tinylid_load(lid_bytes, lid_len);
    free(lid_bytes);
    lid_bytes = NULL;
    if (!lid) {
        snprintf(result_buf, sizeof(result_buf), "ERR:load_tinylid");
        goto cleanup;
    }

    size_t vad_len = 0;
    vad_bytes = read_file_bytes(vad_path, &vad_len);
    if (!vad_bytes) {
        snprintf(result_buf, sizeof(result_buf), "ERR:read_vad");
        goto cleanup;
    }
    if (tinylid_set_vad(lid, vad_bytes, vad_len) != 0) {
        snprintf(result_buf, sizeof(result_buf), "ERR:set_vad");
        goto cleanup;
    }
    free(vad_bytes);
    vad_bytes = NULL;

    int big = pin_to_big_cores();
    uint32_t threads = (requestedThreads > 0) ? (uint32_t)requestedThreads : (uint32_t)(big > 0 ? big : 2);
    if (threads > 8) threads = 8;
    tinylid_set_threads(lid, threads);

    pcm_file = fopen(pcm_path, "rb");
    if (!pcm_file) {
        snprintf(result_buf, sizeof(result_buf), "ERR:open_pcm");
        goto cleanup;
    }

    const size_t window_samples = 16000 * 60; // 60 seconds at 16 kHz
    raw_buf = (int16_t *)malloc(window_samples * sizeof(int16_t));
    float_buf = (float *)malloc(window_samples * sizeof(float));
    if (!raw_buf || !float_buf) {
        snprintf(result_buf, sizeof(result_buf), "ERR:oom");
        goto cleanup;
    }

    int found = 0;
    char detected_lang[64];
    memset(detected_lang, 0, sizeof(detected_lang));
    float prob = 0.0f;

    while (1) {
        if (check_cancelled(env, callback, mid_cancelled)) {
            snprintf(result_buf, sizeof(result_buf), "CANCELLED");
            goto cleanup;
        }
        size_t got = fread(raw_buf, sizeof(int16_t), window_samples, pcm_file);
        if (got == 0) {
            if (ferror(pcm_file)) {
                snprintf(result_buf, sizeof(result_buf), "ERR:read_pcm");
                goto cleanup;
            }
            break;
        }
        for (size_t i = 0; i < got; i++) {
            float_buf[i] = (float)raw_buf[i] / 32768.0f;
        }
        // NULL candidates: consider ALL tinylid languages so unsupported languages are detected accurately.
        found = tinylid_detect(lid, float_buf, got, NULL, detected_lang, sizeof(detected_lang), &prob);
        if (found == 1) {
            snprintf(result_buf, sizeof(result_buf), "OK:%s:%.4f", detected_lang, prob);
            goto cleanup;
        }
        if (found < 0) {
            snprintf(result_buf, sizeof(result_buf), "ERR:tinylid_detect");
            goto cleanup;
        }
    }

    snprintf(result_buf, sizeof(result_buf), "NO_SPEECH");

cleanup:
    if (float_buf) free(float_buf);
    if (raw_buf) free(raw_buf);
    if (pcm_file) fclose(pcm_file);
    if (vad_bytes) free(vad_bytes);
    if (lid_bytes) free(lid_bytes);
    if (lid) tinylid_free(lid);
    if (lid_path) (*env)->ReleaseStringUTFChars(env, jLidPath, lid_path);
    if (vad_path) (*env)->ReleaseStringUTFChars(env, jVadPath, vad_path);
    if (pcm_path) (*env)->ReleaseStringUTFChars(env, jPcmPath, pcm_path);

    return (*env)->NewStringUTF(env, result_buf);
}

static int drain_chunks(
    JNIEnv *env,
    tinyasr_file *file_ctx,
    jobject callback,
    jmethodID mid_on_words,
    jmethodID mid_cancelled
) {
    const char *json_str;
    while ((json_str = tinyasr_file_next(file_ctx)) != NULL) {
        if (check_cancelled(env, callback, mid_cancelled)) {
            return -2;
        }
        if (callback && mid_on_words) {
            // Immediately copy UTF-8 JSON into managed jstring before next tinyasr call
            jstring jChunk = (*env)->NewStringUTF(env, json_str);
            if (!jChunk) {
                return -1;
            }
            (*env)->CallVoidMethod(env, callback, mid_on_words, jChunk);
            (*env)->DeleteLocalRef(env, jChunk);
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                return -1;
            }
        }
    }
    return 0;
}

JNIEXPORT jstring JNICALL
Java_com_yt2txt_app_asr_TinyAsrNative_nativeTranscribeFile(
    JNIEnv *env,
    jclass clazz,
    jstring jAsrPath,
    jstring jVadPath,
    jstring jPcmPath,
    jstring jLang,
    jint beam,
    jint requestedThreads,
    jlong startSample,
    jobject callback
) {
    (void)clazz;
    const char *asr_path = (*env)->GetStringUTFChars(env, jAsrPath, NULL);
    const char *vad_path = (*env)->GetStringUTFChars(env, jVadPath, NULL);
    const char *pcm_path = (*env)->GetStringUTFChars(env, jPcmPath, NULL);
    const char *lang = (*env)->GetStringUTFChars(env, jLang, NULL);

    tinyasr_models *models = NULL;
    tinyasr_file *file_ctx = NULL;
    FILE *pcm_file = NULL;
    int16_t *raw_buf = NULL;
    float *float_buf = NULL;
    char err_buf[512];
    memset(err_buf, 0, sizeof(err_buf));
    char status_buf[640];
    snprintf(status_buf, sizeof(status_buf), "ERR:internal");

    jmethodID mid_cancelled = NULL;
    jmethodID mid_on_words = NULL;
    jmethodID mid_on_progress = NULL;
    if (callback != NULL) {
        jclass cb_cls = (*env)->GetObjectClass(env, callback);
        if (cb_cls != NULL) {
            mid_cancelled = (*env)->GetMethodID(env, cb_cls, "isCancelled", "()Z");
            mid_on_words = (*env)->GetMethodID(env, cb_cls, "onWordsJson", "(Ljava/lang/String;)V");
            mid_on_progress = (*env)->GetMethodID(env, cb_cls, "onProgress", "(FF)V");
            (*env)->DeleteLocalRef(env, cb_cls);
        }
    }

    if (!asr_path || !vad_path || !pcm_path || !lang) {
        snprintf(status_buf, sizeof(status_buf), "ERR:null_arg");
        goto cleanup;
    }

    int big = pin_to_big_cores();
    uint32_t threads = (requestedThreads > 0) ? (uint32_t)requestedThreads : (uint32_t)(big > 0 ? big : 2);
    if (threads > 8) threads = 8;

    models = tinyasr_load_file(asr_path, vad_path, err_buf, sizeof(err_buf));
    if (!models) {
        LOGE("tinyasr_load_file failed: %s", err_buf);
        snprintf(status_buf, sizeof(status_buf), "ERR:load:%s", err_buf);
        goto cleanup;
    }
    tinyasr_set_threads(models, threads);

    uint32_t use_beam = (beam > 0) ? (uint32_t)beam : 4;
    file_ctx = tinyasr_file_new(models, lang, use_beam, err_buf, sizeof(err_buf));
    if (!file_ctx) {
        LOGE("tinyasr_file_new failed: %s", err_buf);
        snprintf(status_buf, sizeof(status_buf), "ERR:file_new:%s", err_buf);
        goto cleanup;
    }

    pcm_file = fopen(pcm_path, "rb");
    if (!pcm_file) {
        snprintf(status_buf, sizeof(status_buf), "ERR:open_pcm");
        goto cleanup;
    }

    float total_sec = 0.0f;
    if (fseek(pcm_file, 0, SEEK_END) == 0) {
        long sz = ftell(pcm_file);
        if (sz > 0) {
            total_sec = (float)sz / (2.0f * 16000.0f);
        }
        rewind(pcm_file);
    }

    // Skip only completed pieces. Kotlin adds this offset to the word timestamps.
    if (startSample < 0 || startSample > INT64_MAX / 2 ||
        fseeko(pcm_file, (off_t)(startSample * 2), SEEK_SET) != 0) {
        snprintf(status_buf, sizeof(status_buf), "ERR:resume_pcm");
        goto cleanup;
    }

    const size_t chunk_samples = 16000; // 1 second chunks
    raw_buf = (int16_t *)malloc(chunk_samples * sizeof(int16_t));
    float_buf = (float *)malloc(chunk_samples * sizeof(float));
    if (!raw_buf || !float_buf) {
        snprintf(status_buf, sizeof(status_buf), "ERR:oom");
        goto cleanup;
    }

    size_t total_pushed = 0;
    while (1) {
        if (check_cancelled(env, callback, mid_cancelled)) {
            snprintf(status_buf, sizeof(status_buf), "CANCELLED");
            goto cleanup;
        }
        size_t got = fread(raw_buf, sizeof(int16_t), chunk_samples, pcm_file);
        if (got == 0) {
            if (ferror(pcm_file)) {
                snprintf(status_buf, sizeof(status_buf), "ERR:read_pcm");
                goto cleanup;
            }
            break;
        }
        for (size_t i = 0; i < got; i++) {
            float_buf[i] = (float)raw_buf[i] / 32768.0f;
        }
        tinyasr_file_push(file_ctx, float_buf, got);
        total_pushed += got;

        int drain_rc = drain_chunks(env, file_ctx, callback, mid_on_words, mid_cancelled);
        if (drain_rc == -2) {
            snprintf(status_buf, sizeof(status_buf), "CANCELLED");
            goto cleanup;
        }
        if (drain_rc != 0) {
            snprintf(status_buf, sizeof(status_buf), "ERR:callback");
            goto cleanup;
        }

        if (callback && mid_on_progress) {
            float pos = tinyasr_file_position(file_ctx);
            if (pos < 0.0f) pos = (float)total_pushed / 16000.0f;
            (*env)->CallVoidMethod(env, callback, mid_on_progress, pos + (float)startSample / 16000.0f, total_sec);
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                snprintf(status_buf, sizeof(status_buf), "ERR:progress_callback");
                goto cleanup;
            }
        }
    }

    if (check_cancelled(env, callback, mid_cancelled)) {
        snprintf(status_buf, sizeof(status_buf), "CANCELLED");
        goto cleanup;
    }

    tinyasr_file_finish(file_ctx);
    int finish_rc = drain_chunks(env, file_ctx, callback, mid_on_words, mid_cancelled);
    if (finish_rc == -2) {
        snprintf(status_buf, sizeof(status_buf), "CANCELLED");
        goto cleanup;
    }
    if (finish_rc != 0) {
        snprintf(status_buf, sizeof(status_buf), "ERR:callback_finish");
        goto cleanup;
    }

    if (callback && mid_on_progress && total_sec > 0.0f) {
        (*env)->CallVoidMethod(env, callback, mid_on_progress, total_sec, total_sec);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
        }
    }

    snprintf(status_buf, sizeof(status_buf), "OK");

cleanup:
    if (float_buf) free(float_buf);
    if (raw_buf) free(raw_buf);
    if (pcm_file) fclose(pcm_file);
    if (file_ctx) tinyasr_file_free(file_ctx);
    if (models) tinyasr_free(models);
    if (asr_path) (*env)->ReleaseStringUTFChars(env, jAsrPath, asr_path);
    if (vad_path) (*env)->ReleaseStringUTFChars(env, jVadPath, vad_path);
    if (pcm_path) (*env)->ReleaseStringUTFChars(env, jPcmPath, pcm_path);
    if (lang) (*env)->ReleaseStringUTFChars(env, jLang, lang);

    return (*env)->NewStringUTF(env, status_buf);
}
