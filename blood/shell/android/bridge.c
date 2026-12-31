// Blood to Java: `quark_call(code, data)` runs dev.arka.quark.Bridge.call on the calling thread.
#include <jni.h>
#include <stdint.h>
#include <stddef.h>

static JavaVM *g_vm;
static jclass g_bridge;
static jmethodID g_call;

int32_t quark_bridge_init(uint64_t vm) {
    JNIEnv *env = NULL;
    g_vm = (JavaVM *)(uintptr_t)vm;
    if ((*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return -1;
    jclass c = (*env)->FindClass(env, "dev/arka/quark/Bridge");
    if (!c) return -1;
    g_bridge = (*env)->NewGlobalRef(env, c);
    g_call = (*env)->GetStaticMethodID(env, c, "call", "(I[B)V");
    (*env)->DeleteLocalRef(env, c);
    return g_bridge && g_call ? 0 : -1;
}

void quark_call(uint32_t code, const uint8_t *data, size_t len) {
    JNIEnv *env = NULL;
    if (!g_call || (*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return;
    jbyteArray a = (*env)->NewByteArray(env, (jsize)len);
    if (!a) { (*env)->ExceptionClear(env); return; }
    if (len) (*env)->SetByteArrayRegion(env, a, 0, (jsize)len, (const jbyte *)data);
    (*env)->CallStaticVoidMethod(env, g_bridge, g_call, (jint)code, a);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionDescribe(env); (*env)->ExceptionClear(env); }
    (*env)->DeleteLocalRef(env, a);
}
