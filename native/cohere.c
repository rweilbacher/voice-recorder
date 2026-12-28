// The bridge between CohereEngine.kt and transcribe.cpp.
#include <jni.h>
#include <string.h>

#include "transcribe.h"

static void fail(JNIEnv *env, const char *message) {
    (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), message);
}

JNIEXPORT jlong JNICALL Java_dev_roland_recorder_transcribe_CohereEngine_load(JNIEnv *env, jclass type, jstring path, jint threads) {
    struct transcribe_session *session = NULL;
    struct transcribe_model_load_params load;
    transcribe_model_load_params_init(&load);
    load.backend = TRANSCRIBE_BACKEND_CPU;
    struct transcribe_session_params params;
    transcribe_session_params_init(&params);
    params.n_threads = threads;
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    transcribe_status status = transcribe_open(file, &load, &params, &session);
    (*env)->ReleaseStringUTFChars(env, path, file);
    if (status != TRANSCRIBE_OK) { fail(env, transcribe_status_string(status)); return 0; }
    return (jlong) (intptr_t) session;
}

// Returns UTF-8 bytes, because JNI strings can't hold every character. Returns null if the model got stuck repeating
// itself, which ends in a truncated text.
JNIEXPORT jbyteArray JNICALL Java_dev_roland_recorder_transcribe_CohereEngine_run(JNIEnv *env, jclass type, jlong handle, jfloatArray sound) {
    struct transcribe_session *session = (struct transcribe_session *) (intptr_t) handle;
    jsize count = (*env)->GetArrayLength(env, sound);
    jfloat *samples = (*env)->GetFloatArrayElements(env, sound, NULL);
    if (!samples) return NULL;
    struct transcribe_run_params params;
    transcribe_run_params_init(&params); // No language, so the model works it out.
    params.timestamps = TRANSCRIBE_TIMESTAMPS_NONE;
    transcribe_status status = transcribe_run(session, samples, count, &params);
    (*env)->ReleaseFloatArrayElements(env, sound, samples, JNI_ABORT);
    if (status == TRANSCRIBE_ERR_OUTPUT_TRUNCATED) return NULL;
    if (status != TRANSCRIBE_OK) { fail(env, transcribe_status_string(status)); return NULL; }
    const char *text = transcribe_full_text(session);
    jsize length = (jsize) strlen(text);
    jbyteArray bytes = (*env)->NewByteArray(env, length);
    if (bytes) (*env)->SetByteArrayRegion(env, bytes, 0, length, (const jbyte *) text);
    return bytes;
}

JNIEXPORT void JNICALL Java_dev_roland_recorder_transcribe_CohereEngine_close(JNIEnv *env, jclass type, jlong handle) {
    struct transcribe_session *session = (struct transcribe_session *) (intptr_t) handle;
    transcribe_close(session);
}
