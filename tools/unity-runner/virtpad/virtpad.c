// PortHub's virtual Xbox pad, read from native code: JNI getters onto dev.porthub.touch.VirtualXboxPad
// (the canonical state TouchOverlay publishes). Managed shims P/Invoke these three functions; the Mono64
// bridge and IL2CPP loader can call them too. Loaded by the Unity template's GameActivity when touch is on.
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

static JavaVM *g_vm;
static jclass g_cls;
static jmethodID g_buttons, g_axis, g_connected;

static JNIEnv *env_now(void) {
    if (!g_vm) return NULL;
    JNIEnv *env = NULL;
    if ((*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK) return env;
    JavaVMAttachArgs args = {JNI_VERSION_1_6, "porthub-virtpad", NULL};
    return (*g_vm)->AttachCurrentThread(g_vm, &env, &args) == JNI_OK ? env : NULL;
}

__attribute__((visibility("default"))) jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    g_vm = vm;
    JNIEnv *env = env_now();
    if (!env) return JNI_VERSION_1_6;
    jclass cls = (*env)->FindClass(env, "dev/porthub/touch/VirtualXboxPad");
    if (cls) {
        g_cls = (*env)->NewGlobalRef(env, cls);
        (*env)->DeleteLocalRef(env, cls);
        g_buttons = (*env)->GetStaticMethodID(env, g_cls, "buttons", "()I");
        g_axis = (*env)->GetStaticMethodID(env, g_cls, "axis", "(I)F");
        g_connected = (*env)->GetStaticMethodID(env, g_cls, "connected", "()Z");
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }
    return JNI_VERSION_1_6;
}

__attribute__((visibility("default"))) int32_t porthub_pad_buttons(void) {
    JNIEnv *env = env_now();
    if (!env || !g_cls || !g_buttons) return 0;
    int32_t v = (*env)->CallStaticIntMethod(env, g_cls, g_buttons);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return 0; }
    return v;
}

__attribute__((visibility("default"))) float porthub_pad_axis(int32_t i) {
    JNIEnv *env = env_now();
    if (!env || !g_cls || !g_axis) return 0.f;
    float v = (*env)->CallStaticFloatMethod(env, g_cls, g_axis, i);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return 0.f; }
    return v;
}

__attribute__((visibility("default"))) int32_t porthub_pad_connected(void) {
    JNIEnv *env = env_now();
    if (!env || !g_cls || !g_connected) return 0;
    int32_t v = (*env)->CallStaticBooleanMethod(env, g_cls, g_connected);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return 0; }
    return v;
}
