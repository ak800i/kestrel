// The JNI layer of kestrel_echo.h, which SpeexEchoCanceller calls.
#include <jni.h>
#include <stdint.h>

#include "kestrel_echo.h"

JNIEXPORT jlong JNICALL Java_dev_kestrel_voice_listen_SpeexEchoCanceller_nativeCreate(JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
    return (jlong) (intptr_t) kestrel_echo_create();
}

// Both arrays hold KESTREL_ECHO_FRAME samples, which the Kotlin side checks.
JNIEXPORT void JNICALL Java_dev_kestrel_voice_listen_SpeexEchoCanceller_nativeProcess(
        JNIEnv *env, jclass type, jlong echo, jfloatArray played, jfloatArray heard) {
    (void) type;
    float play[KESTREL_ECHO_FRAME], hear[KESTREL_ECHO_FRAME];
    (*env)->GetFloatArrayRegion(env, played, 0, KESTREL_ECHO_FRAME, play);
    (*env)->GetFloatArrayRegion(env, heard, 0, KESTREL_ECHO_FRAME, hear);
    kestrel_echo_process((KestrelEcho *) (intptr_t) echo, play, hear);
    (*env)->SetFloatArrayRegion(env, heard, 0, KESTREL_ECHO_FRAME, hear);
}

// Aligned (0 or 1), the delay in milliseconds, the drift in millionths and the reduction in decibels.
JNIEXPORT jfloatArray JNICALL Java_dev_kestrel_voice_listen_SpeexEchoCanceller_nativeState(JNIEnv *env, jclass type, jlong echo) {
    (void) type;
    KestrelEchoState state;
    kestrel_echo_state((const KestrelEcho *) (intptr_t) echo, &state);
    float values[4] = {(float) state.aligned, state.delay_ms, state.drift_ppm, state.reduction_db};
    jfloatArray result = (*env)->NewFloatArray(env, 4);
    if (result) (*env)->SetFloatArrayRegion(env, result, 0, 4, values);
    return result;
}

JNIEXPORT void JNICALL Java_dev_kestrel_voice_listen_SpeexEchoCanceller_nativeDestroy(JNIEnv *env, jclass type, jlong echo) {
    (void) env;
    (void) type;
    kestrel_echo_destroy((KestrelEcho *) (intptr_t) echo);
}
