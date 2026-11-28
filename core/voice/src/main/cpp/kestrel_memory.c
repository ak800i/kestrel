// Kestrel's purge of the native allocator (design spec, section 8.5).
#include <jni.h>
#include <malloc.h>

// Asks the allocator to return the memory of freed allocations to the system with the option that NativeMemory chose by
// the API level: M_PURGE_ALL from API 34 on, which Scudo runs as releaseToOS(ForceAll), or M_PURGE, the only purge that
// Android 13 knows. Returns mallopt's answer, 1 when the allocator took the option, and 0 for any other option, so that
// the library changes no other setting of the allocator.
JNIEXPORT jint JNICALL Java_dev_kestrel_voice_NativeMemory_nativePurge(JNIEnv *env, jclass type, jint option) {
    (void) env;
    (void) type;
    if (option != M_PURGE && option != M_PURGE_ALL) return 0;
    return mallopt(option, 0);
}
