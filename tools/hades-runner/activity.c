// Temporary developer activity. All input files and the log are app-private.
#include <android/native_activity.h>
#include <android/native_window_jni.h>
#include <pthread.h>
#include <unistd.h>
#include <stdio.h>
#include <dlfcn.h>
#include <stdlib.h>
#include <string.h>
#include "display.h"
#include "wsi.h"

// A declared Android Vulkan feature does not ensure that the installed
// driver can create an instance and expose a graphics queue and swapchain.
static int usable_gpu(VkPhysicalDevice gpu)
{
    VkPhysicalDeviceProperties props;
    vkGetPhysicalDeviceProperties(gpu, &props);
    if (props.apiVersion < VK_API_VERSION_1_1) return 0;
    uint32_t n = 0;
    vkGetPhysicalDeviceQueueFamilyProperties(gpu, &n, NULL);
    VkQueueFamilyProperties *queues = calloc(n, sizeof *queues);
    if (!queues) return 0;
    vkGetPhysicalDeviceQueueFamilyProperties(gpu, &n, queues);
    int graphics = 0;
    for (uint32_t i = 0; i < n; ++i)
        graphics |= (queues[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) != 0;
    free(queues);
    if (!graphics || vkEnumerateDeviceExtensionProperties(gpu, NULL, &n, NULL) != VK_SUCCESS) return 0;
    VkExtensionProperties *extensions = calloc(n, sizeof *extensions);
    if (!extensions) return 0;
    int swapchain = 0;
    if (vkEnumerateDeviceExtensionProperties(gpu, NULL, &n, extensions) == VK_SUCCESS)
        for (uint32_t i = 0; i < n; ++i)
            if (!strcmp(extensions[i].extensionName, VK_KHR_SWAPCHAIN_EXTENSION_NAME)) swapchain = 1;
    free(extensions);
    return swapchain;
}

static char probed_gpu[256];

static int probe_vulkan(void)
{
    const char *extensions[] = {VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};
    VkApplicationInfo app = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_1};
    VkInstanceCreateInfo info = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .pApplicationInfo = &app, .enabledExtensionCount = 2, .ppEnabledExtensionNames = extensions};
    VkInstance instance;
    if (vkCreateInstance(&info, NULL, &instance) != VK_SUCCESS) return 0;
    uint32_t n = 1;
    VkPhysicalDevice gpu;
    VkResult result = vkEnumeratePhysicalDevices(instance, &n, &gpu);
    int supported = (result == VK_SUCCESS || result == VK_INCOMPLETE) && n && usable_gpu(gpu);
    if (supported) {
        VkPhysicalDeviceProperties props;
        vkGetPhysicalDeviceProperties(gpu, &props);
        snprintf(probed_gpu, sizeof probed_gpu, "%s", props.deviceName);
    }
    vkDestroyInstance(instance, NULL);
    return supported;
}

JNIEXPORT jboolean JNICALL
Java_dev_porthub_hadesprobe_SetupActivity_driverReady(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    hades_vk_ensure();
    if (!hades_vk_ready()) return JNI_FALSE;
    if (probe_vulkan()) {
        // AdrenoTools falls back to Android's driver without saying so when the selected one can't load.
        if (hades_vk_using_custom() && !hades_vk_selected_loaded()) {
            if (!hades_vk_fallback("selected driver was not loaded")) return JNI_FALSE;
            return probe_vulkan() ? JNI_TRUE : JNI_FALSE;
        }
        if (hades_vk_using_custom()) hades_vk_write_used(probed_gpu);
        return JNI_TRUE;
    }
    if (hades_vk_using_custom()) {
        if (!hades_vk_fallback("selected driver failed to start Vulkan 1.1")) return JNI_FALSE;
        return probe_vulkan() ? JNI_TRUE : JNI_FALSE;
    }
    return JNI_FALSE;
}

int hades_probe(int argc, char **argv);
void audio_init(void);
void audio_pause(int pause);
void render_pause(int pause);
static ANativeWindow *persistent;
static int resumed;

static void pause_game(ANativeActivity *app)
{
    (void)app;
    resumed = 0;
    render_pause(1);
    audio_pause(1);
}
static void resume_game(ANativeActivity *app)
{
    (void)app;
    resumed = 1;
    audio_pause(0);
    render_pause(0);
}
void display_window(int width, int height);

void attach_input(ANativeActivity *, AInputQueue *);
void detach_input(ANativeActivity *, AInputQueue *);
void input_focus(ANativeActivity *, int);
static void *worker(void *arg)
{
    (void)arg;
    char *args[] = {"hades-probe", "--launch", NULL};
    int status = hades_probe(2, args);
    fprintf(stderr, "[hades] probe status %d\n", status);
    return NULL;
}

static void created(ANativeActivity *app, ANativeWindow *window)
{
    static int started;
    JNIEnv *env = app->env;
    int width = ANativeWindow_getWidth(window), height = ANativeWindow_getHeight(window);
    display_window(width, height);
    int render_w = width, render_h = height;
    display_render_size(&render_w, &render_h);
    jclass cls = (*env)->GetObjectClass(env, app->clazz);
    jmethodID method = (*env)->GetMethodID(env, cls, "renderSurface", "(IIII)Landroid/view/Surface;");
    jobject surface = (*env)->CallObjectMethod(env, app->clazz, method, width, height, render_w, render_h);
    (*env)->DeleteLocalRef(env, cls);
    if ((*env)->ExceptionCheck(env)) return;
    if (surface) {
        if (!persistent) persistent = ANativeWindow_fromSurface(env, surface);
        (*env)->DeleteLocalRef(env, surface);
    }
    fprintf(stderr, "[hades] persistent surface %d\n", persistent != NULL);
    hades_set_window(persistent ? persistent : window);
    if (resumed) render_pause(0);
    if (started) return;
    started = 1;
    pthread_t thread;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 8 << 20);
    int error = pthread_create(&thread, &attr, worker, NULL);
    pthread_attr_destroy(&attr);
    if (error) ANativeActivity_finish(app);
    else pthread_detach(thread);
}

static void destroyed(ANativeActivity *app, ANativeWindow *window)
{
    (void)app; (void)window;
    render_pause(1);
    if (!persistent) hades_set_window(NULL);
}

// Called at once and again when the screen changes rate. Android 11 and later;
// the library is built for older versions, so look the functions up.
void hades_screen_period(int64_t ns);
static void screen_rate(int64_t ns, void *data)
{
    (void)data;
    hades_screen_period(ns);
}
static void watch_screen_rate(void)
{
    static int watching;
    void *(*get)(void) = dlsym(RTLD_DEFAULT, "AChoreographer_getInstance");
    void (*watch)(void *, void (*)(int64_t, void *), void *) =
        dlsym(RTLD_DEFAULT, "AChoreographer_registerRefreshRateCallback");
    void *choreographer = get && watch && !watching ? get() : NULL;
    if (!choreographer) return;
    watching = 1;
    watch(choreographer, screen_rate, NULL);
}

void ANativeActivity_onCreate(ANativeActivity *app, void *state, size_t size)
{
    (void)state; (void)size;
    if (chdir(app->internalDataPath) || !freopen("probe.log", "w", stderr)) {
        ANativeActivity_finish(app);
        return;
    }
    setvbuf(stderr, NULL, _IONBF, 0);
    audio_init();
    watch_screen_rate();
    app->callbacks->onPause = pause_game;
    app->callbacks->onResume = resume_game;
    app->callbacks->onInputQueueCreated = attach_input;
    app->callbacks->onWindowFocusChanged = input_focus;
    app->callbacks->onInputQueueDestroyed = detach_input;
    app->callbacks->onNativeWindowCreated = created;
    app->callbacks->onNativeWindowDestroyed = destroyed;
}
