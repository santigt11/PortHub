// libvulkan.so for the Keep Driving runner: forwards all Vulkan calls to a
// driver selected at runtime through AdrenoTools (RADV Xclipse package) with
// the Android system driver as fallback. The forwarding symbols themselves are
// generated in vkshim_slots.S / vkshim_syms.c.
#include <adrenotools/driver.h>
#include <vulkan/vulkan_core.h>
#include <android/log.h>
#include <dlfcn.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cstdarg>
#include <mutex>
#include <string>

#define TAG "KdVk"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

extern "C" {
extern const char *const kd_vk_names[];
extern void *kd_vk_slots[];
}

namespace {
std::recursive_mutex g_lock;
bool g_init;
bool g_initializing;
void *g_lib;
PFN_vkGetInstanceProcAddr g_gipa;
PFN_vkGetDeviceProcAddr g_gdpa;
VkInstance g_instance;

std::string trimSlash(const char *p)
{
    if (!p) return {};
    std::string s(p);
    while (!s.empty() && s.back() == '/') s.pop_back();
    return s;
}

void filelog(const char *fmt, ...)
{
    const char *p = getenv("PORTHUB_DRIVER_STATUS");
    if (!p || !*p) return;
    FILE *f = fopen(p, "a");
    if (!f) return;
    va_list ap; va_start(ap, fmt);
    vfprintf(f, fmt, ap);
    va_end(ap);
    fputc('\n', f);
    fclose(f);
}

// Writes the fields PortHub's Starts.driverError() reads when a selected driver falls back to Android's.
void writeStatus(const char *dir, const char *error)
{
    const char *p = getenv("PORTHUB_DRIVER_STATUS");
    if (!p || !*p) return;
    FILE *f = fopen(p, "w");
    if (!f) return;
    if (dir && *dir) fprintf(f, "dir=%s\n", dir);
    if (error && *error) fprintf(f, "error=%s\n", error);
    fclose(f);
}

void writeDriverUsed()
{
    const char *p = getenv("PORTHUB_DRIVER_USED");
    if (!p || !*p) return;
    char name[128] = {0};
    FILE *gf = fopen("/sys/kernel/gpu/gpu_model", "r");
    if (gf) {
        if (fgets(name, sizeof name, gf)) {
            char *e = name + strlen(name);
            while (e > name && (e[-1] == '\n' || e[-1] == '\r' || e[-1] == ' ' || e[-1] == '\t')) *--e = 0;
        }
        fclose(gf);
    }
    FILE *f = fopen(p, "w");
    if (f) {
        fprintf(f, "%s\n", name[0] ? name : "custom Vulkan driver");
        fclose(f);
    }
}

void openLocked()
{
    if (g_initializing) return;
    g_initializing = true;
    const char *hooks = getenv("PORTHUB_DRIVER_HOOKS");
    const char *dir = getenv("PORTHUB_DRIVER_DIR");
    const char *lib = getenv("PORTHUB_DRIVER_LIB");
    std::string hooksDir = trimSlash(hooks);
    std::string dirNorm = trimSlash(dir);
    bool customRequested = !hooksDir.empty() && dir && *dir && lib && *lib;
    if (customRequested) writeStatus(dirNorm.c_str(), nullptr);
    filelog("open: hooks='%s' dir='%s' lib='%s'", hooksDir.c_str(), dir ? dir : "", lib ? lib : "");
    if (customRequested) {
        std::string dd = dirNorm + "/";
        void *h = adrenotools_open_libvulkan(RTLD_NOW, ADRENOTOOLS_DRIVER_CUSTOM, nullptr,
            hooksDir.c_str(), dd.c_str(), lib, nullptr, nullptr);
        filelog("adrenotools_open_libvulkan(custom) -> %p", h);
        if (h) {
            g_lib = h;
            g_gipa = (PFN_vkGetInstanceProcAddr)dlsym(h, "vkGetInstanceProcAddr");
            g_gdpa = (PFN_vkGetDeviceProcAddr)dlsym(h, "vkGetDeviceProcAddr");
            if (g_gipa) {
                writeStatus(dirNorm.c_str(), nullptr);
                writeDriverUsed();
                LOGI("custom Vulkan driver opened: %s%s", dd.c_str(), lib);
                g_initializing = false; g_init = true; return;
            }
            LOGW("custom driver handle has no vkGetInstanceProcAddr");
            g_lib = nullptr;
            writeStatus(dirNorm.c_str(), "custom driver has no vkGetInstanceProcAddr");
        } else {
            LOGW("adrenotools could not open custom driver %s%s", dd.c_str(), lib);
            writeStatus(dirNorm.c_str(), "adrenotools could not open custom driver");
        }
    }
    void *sys = nullptr;
    if (!hooksDir.empty()) {
        sys = adrenotools_open_libvulkan(RTLD_NOW, 0, nullptr, hooksDir.c_str(), nullptr, nullptr, nullptr, nullptr);
    }
    if (!sys) sys = dlopen("/system/lib64/libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (sys) {
        g_lib = sys;
        g_gipa = (PFN_vkGetInstanceProcAddr)dlsym(sys, "vkGetInstanceProcAddr");
        g_gdpa = (PFN_vkGetDeviceProcAddr)dlsym(sys, "vkGetDeviceProcAddr");
        filelog("system fallback handle %p gipa %p", sys, (void *)g_gipa);
        LOGI("using Android system Vulkan driver");
    } else {
        filelog("no Vulkan driver available");
        LOGW("could not open any Vulkan driver");
    }
    g_init = true;
    g_initializing = false;
}

void ensureOpen()
{
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    if (!g_init) openLocked();
}

void fillSlotsLocked(VkInstance instance)
{
    int missing = 0;
    for (int i = 0; kd_vk_names[i]; ++i) {
        void *p = g_gipa ? (void *)g_gipa(instance, kd_vk_names[i]) : nullptr;
        if (!p && g_gipa) p = (void *)g_gipa(VK_NULL_HANDLE, kd_vk_names[i]);
        kd_vk_slots[i] = p;
        if (!p) {
            ++missing;
            LOGW("Vulkan function unresolved: %s", kd_vk_names[i]);
        }
    }
    LOGI("Vulkan slots filled: %d missing", missing);
}
} // namespace

__attribute__((constructor)) static void kd_vkshim_ctor()
{
    filelog("vkshim constructor");
}

extern "C" __attribute__((visibility("default"))) int kd_vulkan_shim_marker(void) { return 1; }

extern "C" {

__attribute__((visibility("default")))
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance instance, const char *name)
{
    if (!name) return nullptr;
    if (!strcmp(name, "vkGetInstanceProcAddr")) return (PFN_vkVoidFunction)&vkGetInstanceProcAddr;
    if (!strcmp(name, "vkGetDeviceProcAddr")) return (PFN_vkVoidFunction)&vkGetDeviceProcAddr;
    if (!strcmp(name, "vkCreateInstance")) return (PFN_vkVoidFunction)&vkCreateInstance;
    if (!strcmp(name, "vkDestroyInstance")) return (PFN_vkVoidFunction)&vkDestroyInstance;
    ensureOpen();
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    return g_gipa ? g_gipa(instance, name) : nullptr;
}

__attribute__((visibility("default")))
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(VkDevice device, const char *name)
{
    if (!name) return nullptr;
    if (!strcmp(name, "vkGetDeviceProcAddr")) return (PFN_vkVoidFunction)&vkGetDeviceProcAddr;
    ensureOpen();
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    if (g_gdpa) {
        void *p = (void *)g_gdpa(device, name);
        if (p) return (PFN_vkVoidFunction)p;
    }
    return g_gipa ? g_gipa(g_instance, name) : nullptr;
}

__attribute__((visibility("default")))
VKAPI_ATTR VkResult VKAPI_CALL vkCreateInstance(const VkInstanceCreateInfo *info,
    const VkAllocationCallbacks *alloc, VkInstance *instance)
{
    ensureOpen();
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    if (!g_gipa) return VK_ERROR_INITIALIZATION_FAILED;
    PFN_vkCreateInstance fn = (PFN_vkCreateInstance)g_gipa(VK_NULL_HANDLE, "vkCreateInstance");
    if (!fn) return VK_ERROR_INITIALIZATION_FAILED;
    VkResult r = fn(info, alloc, instance);
    if (r == VK_SUCCESS && instance && *instance) {
        g_instance = *instance;
        fillSlotsLocked(g_instance);
    }
    return r;
}

__attribute__((visibility("default")))
VKAPI_ATTR void VKAPI_CALL vkDestroyInstance(VkInstance instance, const VkAllocationCallbacks *alloc)
{
    ensureOpen();
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    if (!g_gipa) return;
    PFN_vkDestroyInstance fn = (PFN_vkDestroyInstance)g_gipa(instance, "vkDestroyInstance");
    if (fn) fn(instance, alloc);
    if (instance == g_instance) {
        g_instance = VK_NULL_HANDLE;
        for (int i = 0; kd_vk_names[i]; ++i) kd_vk_slots[i] = nullptr;
    }
}

__attribute__((visibility("default")))
VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceVersion(uint32_t *version)
{
    ensureOpen();
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    PFN_vkEnumerateInstanceVersion fn = g_gipa ? (PFN_vkEnumerateInstanceVersion)g_gipa(VK_NULL_HANDLE, "vkEnumerateInstanceVersion") : nullptr;
    if (fn) return fn(version);
    if (version) *version = VK_API_VERSION_1_0;
    return VK_SUCCESS;
}

__attribute__((visibility("default")))
VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceExtensionProperties(const char *layer,
    uint32_t *count, VkExtensionProperties *props)
{
    ensureOpen();
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    PFN_vkEnumerateInstanceExtensionProperties fn = g_gipa ? (PFN_vkEnumerateInstanceExtensionProperties)g_gipa(VK_NULL_HANDLE, "vkEnumerateInstanceExtensionProperties") : nullptr;
    return fn ? fn(layer, count, props) : VK_ERROR_INITIALIZATION_FAILED;
}

__attribute__((visibility("default")))
VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceLayerProperties(uint32_t *count, VkLayerProperties *props)
{
    ensureOpen();
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    PFN_vkEnumerateInstanceLayerProperties fn = g_gipa ? (PFN_vkEnumerateInstanceLayerProperties)g_gipa(VK_NULL_HANDLE, "vkEnumerateInstanceLayerProperties") : nullptr;
    return fn ? fn(count, props) : VK_ERROR_INITIALIZATION_FAILED;
}

} // extern "C"
