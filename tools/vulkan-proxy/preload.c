// Cargador del proxy Vulkan local para el runner de Unity.
// GameActivity lo llama (solo si la receta trae drivers=on, hay un driver elegido y no es modo seguro)
// antes de crear UnityPlayer. dlopen con RTLD_GLOBAL deja la copia de la app (<nativeLibraryDir>/libvulkan.so)
// cargada y visible en el namespace de la app, para que libunity.so la use en lugar de /system/lib64/libvulkan.so.
// System.loadLibrary("vulkan") no está probado: puede cargar en otro namespace o ser ignorado por Unity.
#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>
#include <stddef.h>

#define TAG "PortHubVk"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

static int g_preloaded = 0;

JNIEXPORT jboolean JNICALL
Java_dev_porthub_unityrunner_GameActivity_nativePreloadVulkan(JNIEnv *env, jclass cls, jstring path) {
    (void) cls;
    if (path == NULL) return JNI_FALSE;
    if (g_preloaded) return JNI_TRUE;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    if (p == NULL) return JNI_FALSE;

    // Comprobar solo si nuestro proxy ya está cargado por su ruta. No mirar "libvulkan.so" a secas:
    // Android/HWUI puede tener ya cargado el libvulkan.so del sistema en el proceso y Unity debe usar el nuestro.
    void *existing = dlopen(p, RTLD_NOW | RTLD_NOLOAD);
    if (existing) {
        if (dlsym(existing, "porthub_vulkan_proxy_marker") != NULL) {
            (*env)->ReleaseStringUTFChars(env, path, p);
            g_preloaded = 1;
            LOGI("%s", "Vulkan proxy already loaded");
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
    void *marker = dlsym(h, "porthub_vulkan_proxy_marker");
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (marker == NULL) {
        LOGW("%s", "the libvulkan.so loaded is not PortHub's proxy");
        return JNI_FALSE;
    }
    g_preloaded = 1;
    LOGI("%s", "Vulkan proxy preloaded");
    return JNI_TRUE;
}
