#define _GNU_SOURCE
#include <android/log.h>
#include <jni.h>
#include <pthread.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include "tinyasr.h"

#define LOG_TAG "DakhlTinyASR"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define MAX_THREADS 4
#define STACK_PCM_SAMPLES 8192

static __thread char g_last_err[512] = {0};

static cpu_set_t g_pin_set;
static int g_pin_cores = 0;
static int g_all_cores = 0;
static int g_threads = 1;

static double monotonic_seconds(void) {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return (double)t.tv_sec + (double)t.tv_nsec / 1e9;
}

/**
 * Selects the fast CPU cluster once and caps thread count at MAX_THREADS:
 * - Uses 90% capacity threshold when >= 2 prime/big cores exist (e.g. 2+6).
 * - Drops to 60% capacity threshold for 1+3+4 SoCs so the single prime core
 *   is paired with performance cores (never little cores).
 */
static void read_cores(void) {
  int cap[CPU_SETSIZE];
  int n = 0;
  int max = 0;
  for (; n < CPU_SETSIZE; n++) {
    char path[64];
    snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
    FILE *f = fopen(path, "r");
    if (f == NULL) break;
    if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
    fclose(f);
    if (cap[n] > max) max = cap[n];
  }
  g_all_cores = n;
  if (max <= 0) {
    long online = sysconf(_SC_NPROCESSORS_ONLN);
    if (online > 1) {
      g_threads = online < MAX_THREADS ? (int)online : MAX_THREADS;
    }
    return;
  }

  int big = 0;
  for (int i = 0; i < n; i++) {
    if (cap[i] * 10 >= max * 9) big++;
  }
  const int pct = big >= 2 ? 9 : 6;
  CPU_ZERO(&g_pin_set);
  g_pin_cores = 0;
  for (int i = 0; i < n; i++) {
    if (cap[i] * 10 >= max * pct) {
      CPU_SET(i, &g_pin_set);
      g_pin_cores++;
    }
  }
  g_threads = g_pin_cores < MAX_THREADS ? g_pin_cores : MAX_THREADS;
  if (g_threads < 1) g_threads = 1;
}

static void init_cores(void) {
  static pthread_once_t once = PTHREAD_ONCE_INIT;
  pthread_once(&once, read_cores);
}

JNIEXPORT void JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativePinFast(
    JNIEnv *env, jobject thiz) {
  (void)env;
  (void)thiz;
  init_cores();
  if (g_pin_cores > 0 && g_pin_cores < g_all_cores) {
    sched_setaffinity(0, sizeof(g_pin_set), &g_pin_set);
  }
}

JNIEXPORT jint JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativeVersion(
    JNIEnv *env, jobject thiz) {
  (void)env;
  (void)thiz;
  return (jint)tinyasr_version();
}

JNIEXPORT jstring JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativeGetLastError(
    JNIEnv *env, jobject thiz) {
  (void)thiz;
  return (*env)->NewStringUTF(env, g_last_err);
}

JNIEXPORT jlong JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativeLoadFile(
    JNIEnv *env, jobject thiz, jstring j_asr_path, jstring j_vad_path) {
  (void)thiz;
  g_last_err[0] = '\0';
  if (j_asr_path == NULL || j_vad_path == NULL) {
    snprintf(g_last_err, sizeof(g_last_err), "Null model path");
    return 0L;
  }

  const char *asr_path = (*env)->GetStringUTFChars(env, j_asr_path, NULL);
  const char *vad_path = (*env)->GetStringUTFChars(env, j_vad_path, NULL);
  if (asr_path == NULL || vad_path == NULL) {
    if (asr_path) (*env)->ReleaseStringUTFChars(env, j_asr_path, asr_path);
    if (vad_path) (*env)->ReleaseStringUTFChars(env, j_vad_path, vad_path);
    snprintf(g_last_err, sizeof(g_last_err), "Failed to read model path UTF chars");
    return 0L;
  }

  tinyasr_models *m = tinyasr_load_file(asr_path, vad_path, g_last_err, sizeof(g_last_err));

  (*env)->ReleaseStringUTFChars(env, j_asr_path, asr_path);
  (*env)->ReleaseStringUTFChars(env, j_vad_path, vad_path);

  if (m == NULL) {
    LOGE("tinyasr_load_file failed: %s", g_last_err);
    return 0L;
  }

  init_cores();
  tinyasr_set_threads(m, (uint32_t)g_threads);
  LOGI("tinyasr loaded (v%u, %d thread(s), pinned %d of %d cores, langs=%u)",
       tinyasr_version(), g_threads, g_pin_cores, g_all_cores, tinyasr_lang_count(m));
  return (jlong)(intptr_t)m;
}

JNIEXPORT void JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativeFree(
    JNIEnv *env, jobject thiz, jlong models_ptr) {
  (void)env;
  (void)thiz;
  if (models_ptr != 0L) {
    tinyasr_free((tinyasr_models *)(intptr_t)models_ptr);
  }
}

JNIEXPORT jobjectArray JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativeListLanguages(
    JNIEnv *env, jobject thiz, jlong models_ptr) {
  (void)thiz;
  const tinyasr_models *m = (const tinyasr_models *)(intptr_t)models_ptr;
  const uint32_t count = m ? tinyasr_lang_count(m) : 0;
  jclass stringClass = (*env)->FindClass(env, "java/lang/String");
  if (stringClass == NULL) return NULL;
  jobjectArray arr = (*env)->NewObjectArray(env, (jsize)count, stringClass, NULL);
  if (arr == NULL) return NULL;
  for (uint32_t i = 0; i < count; i++) {
    const char *lang = tinyasr_lang(m, i);
    if (lang == NULL) continue;
    jstring s = (*env)->NewStringUTF(env, lang);
    if (s != NULL) {
      (*env)->SetObjectArrayElement(env, arr, (jsize)i, s);
      (*env)->DeleteLocalRef(env, s);
    }
  }
  return arr;
}

JNIEXPORT jlong JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativeSessionNew(
    JNIEnv *env, jobject thiz, jlong models_ptr, jstring j_lang, jint beam, jboolean low_cpu) {
  (void)thiz;
  g_last_err[0] = '\0';
  const tinyasr_models *m = (const tinyasr_models *)(intptr_t)models_ptr;
  if (m == NULL || j_lang == NULL) {
    snprintf(g_last_err, sizeof(g_last_err), "Invalid models or language");
    return 0L;
  }
  const char *lang = (*env)->GetStringUTFChars(env, j_lang, NULL);
  if (lang == NULL) return 0L;

  tinyasr_session *s = tinyasr_session_new(
      m, lang, monotonic_seconds, (uint32_t)beam, low_cpu ? 1 : 0, g_last_err, sizeof(g_last_err));
  (*env)->ReleaseStringUTFChars(env, j_lang, lang);

  if (s == NULL) {
    LOGE("tinyasr_session_new failed: %s", g_last_err);
    return 0L;
  }
  return (jlong)(intptr_t)s;
}

JNIEXPORT void JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativeSessionSetContext(
    JNIEnv *env, jobject thiz, jlong session_ptr, jstring j_title, jstring j_desc, jstring j_caption,
    jfloat score) {
  (void)thiz;
  tinyasr_session *s = (tinyasr_session *)(intptr_t)session_ptr;
  if (s == NULL) return;
  const char *title = j_title ? (*env)->GetStringUTFChars(env, j_title, NULL) : NULL;
  const char *desc = j_desc ? (*env)->GetStringUTFChars(env, j_desc, NULL) : NULL;
  const char *caption = j_caption ? (*env)->GetStringUTFChars(env, j_caption, NULL) : NULL;

  tinyasr_session_set_context(s, title, desc, caption, (float)score);

  if (title) (*env)->ReleaseStringUTFChars(env, j_title, title);
  if (desc) (*env)->ReleaseStringUTFChars(env, j_desc, desc);
  if (caption) (*env)->ReleaseStringUTFChars(env, j_caption, caption);
}

/**
 * Converts 16 kHz mono PCM16 little-endian bytes [offset, offset + length) directly to float32
 * in [-1, 1] and feeds them into tinyasr_session_push. Uses a stack scratch buffer for typical
 * chunks (<= 8192 samples / 512 ms) to avoid per-chunk heap allocation.
 */
JNIEXPORT jstring JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativeSessionPushPcm16(
    JNIEnv *env, jobject thiz, jlong session_ptr, jbyteArray j_pcm, jint offset, jint length) {
  (void)thiz;
  tinyasr_session *s = (tinyasr_session *)(intptr_t)session_ptr;
  if (s == NULL || j_pcm == NULL || offset < 0 || length < 2) return NULL;

  const jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
  if (offset > arr_len || length > arr_len - offset) return NULL;

  const size_t n = (size_t)(length / 2);
  if (n == 0) return NULL;

  float stack_buf[STACK_PCM_SAMPLES];
  float *audio = n <= STACK_PCM_SAMPLES ? stack_buf : (float *)malloc(n * sizeof(float));
  if (audio == NULL) return NULL;

  jbyte *bytes = (*env)->GetByteArrayElements(env, j_pcm, NULL);
  if (bytes == NULL) {
    if (audio != stack_buf) free(audio);
    return NULL;
  }

  const uint8_t *p = (const uint8_t *)bytes + offset;
  for (size_t i = 0; i < n; i++) {
    const int16_t sample = (int16_t)((uint16_t)p[i * 2] | ((uint16_t)p[i * 2 + 1] << 8));
    audio[i] = (float)sample * (1.0f / 32768.0f);
  }
  (*env)->ReleaseByteArrayElements(env, j_pcm, bytes, JNI_ABORT);

  const char *events = tinyasr_session_push(s, audio, n);
  if (audio != stack_buf) free(audio);

  return events != NULL ? (*env)->NewStringUTF(env, events) : NULL;
}

JNIEXPORT jstring JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativeSessionFinish(
    JNIEnv *env, jobject thiz, jlong session_ptr) {
  (void)thiz;
  tinyasr_session *s = (tinyasr_session *)(intptr_t)session_ptr;
  if (s == NULL) return NULL;
  const char *events = tinyasr_session_finish(s);
  return events != NULL ? (*env)->NewStringUTF(env, events) : NULL;
}

JNIEXPORT void JNICALL Java_com_hesab_app_stt_TinyAsrNative_nativeSessionFree(
    JNIEnv *env, jobject thiz, jlong session_ptr) {
  (void)env;
  (void)thiz;
  if (session_ptr != 0L) {
    tinyasr_session_free((tinyasr_session *)(intptr_t)session_ptr);
  }
}
