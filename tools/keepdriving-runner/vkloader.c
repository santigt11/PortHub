// Preloads the app's libvulkan.so (PortHub's Vulkan proxy with AdrenoTools)
// before the native activity loads libkdprobe. Mirrors tools/vulkan-proxy/preload.c.
#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>
#include <stddef.h>

#define TAG "KdVk"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

static int preloaded;

JNIEXPORT jboolean JNICALL
Java_dev_porthub_kdprobe_GameActivity_preloadVulkan(JNIEnv *env, jclass cls, jstring path) {
    (void)cls;
    if (path == NULL) return JNI_FALSE;
    if (preloaded) return JNI_TRUE;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    if (p == NULL) return JNI_FALSE;
    void *existing = dlopen(p, RTLD_NOW | RTLD_NOLOAD);
    if (existing) {
        if (dlsym(existing, "kd_vulkan_shim_marker") != NULL) {
            (*env)->ReleaseStringUTFChars(env, path, p);
            preloaded = 1;
            LOGI("%s", "Vulkan shim already loaded");
            return JNI_TRUE;
        }
        dlclose(existing);
    }
    void *h = dlopen(p, RTLD_NOW | RTLD_GLOBAL);
    if (h == NULL) {
        LOGW("could not preload %s: %s", p, dlerror());
        (*env)->ReleaseStringUTFChars(env, path, p);
        return JNI_FALSE;
    }
    void *marker = dlsym(h, "kd_vulkan_shim_marker");
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (marker == NULL) {
        LOGW("%s", "the libvulkan.so loaded is not our shim");
        return JNI_FALSE;
    }
    preloaded = 1;
    LOGI("%s", "Vulkan proxy preloaded");
    return JNI_TRUE;
}
