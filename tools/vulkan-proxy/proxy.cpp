// libvulkan.so de PortHub para el runner de Unity: permite que Unity use el driver Vulkan que el jugador
// eligió en PortHub (p. ej. RADV Xclipse) mediante AdrenoTools, sin root.
//
// El ICD personalizado de AdrenoTools no se carga al llamar a adrenotools_open_libvulkan (lo hace el hook
// cuando el loader de Vulkan abre el HAL, normalmente dentro de vkCreateInstance). Por eso no se comprueba
// /proc/self/maps al abrir: la validación se hace en el primer vkCreateInstance, que crea la instancia, mira
// que el driver esté realmente mapeado y que enumere al menos un dispositivo físico, y solo entonces escribe
// el estado. Si el driver falla o no carga, se descarta esa instancia y se repite con el Vulkan de Android.
#include <adrenotools/driver.h>
#include <dlfcn.h>
#include <vulkan/vulkan.h>
#include <android/log.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <mutex>
#include <string>

#define TAG "PortHubVk"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

// Declaraciones de las funciones exportadas (las usan los ayudantes antes de definirlas).
extern "C" {
__attribute__((visibility("default"))) int porthub_vulkan_proxy_marker();
__attribute__((visibility("default"))) VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance instance, const char *pName);
__attribute__((visibility("default"))) VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(VkDevice device, const char *pName);
__attribute__((visibility("default"))) VKAPI_ATTR VkResult VKAPI_CALL vkCreateInstance(const VkInstanceCreateInfo *pCreateInfo, const VkAllocationCallbacks *pAllocator, VkInstance *pInstance);
}

namespace {
std::recursive_mutex g_lock;
void *g_lib = nullptr;
PFN_vkGetInstanceProcAddr g_gipa = nullptr;
PFN_vkGetDeviceProcAddr g_gdpa = nullptr;
bool g_opened = false;
bool g_customRequested = false;
bool g_customPending = false;
bool g_customActive = false;
std::string g_hooksDir;
std::string g_driverDir;
std::string g_driverLib;
std::string g_customFile;

std::string trimSlash(const char *p) {
    if (!p) return {};
    std::string s(p);
    while (!s.empty() && s.back() == '/') s.pop_back();
    return s;
}

std::string withSlash(const std::string &s) {
    if (s.empty() || s.back() == '/') return s;
    return s + "/";
}

// Texto de una línea, sin caracteres de control, para los ficheros de estado y los logs.
std::string clean(const char *p, size_t maxLen = 300) {
    if (!p) return {};
    std::string out;
    for (; *p && out.size() < maxLen; ++p) {
        unsigned char c = static_cast<unsigned char>(*p);
        out.push_back(c >= 0x20 && c != 0x7f ? static_cast<char>(c) : ' ');
    }
    while (!out.empty() && (out.back() == ' ' || out.back() == '\n' || out.back() == '\r')) out.pop_back();
    return out;
}

bool mappedFile(const std::string &path) {
    if (path.empty()) return false;
    size_t slash = path.find_last_of('/');
    std::string base = slash == std::string::npos ? path : path.substr(slash + 1);
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return false;
    char line[2048];
    bool full = false, byName = false;
    while (fgets(line, sizeof line, f)) {
        if (strstr(line, path.c_str())) { full = true; break; }
        if (!base.empty()) {
            const char *hit = line;
            while ((hit = strstr(hit, base.c_str())) != nullptr) {
                if (hit == line || hit[-1] == '/') { byName = true; break; }
                ++hit;
            }
        }
    }
    fclose(f);
    return full || byName;
}

void writeText(const char *envName, const char *text) {
    const char *p = getenv(envName);
    if (!p || !*p) return;
    if (FILE *f = fopen(p, "w")) {
        fprintf(f, "%s\n", text ? text : "");
        fflush(f);
        fclose(f);
    }
}

void writeUsed(const std::string &name) { writeText("PORTHUB_DRIVER_USED", name.c_str()); }

// Estado del último arranque que pidió un driver personalizado. Lo lee BridgeProvider en PortHub.
void writeStatus(const char *state, const std::string &error, const std::string &used) {
    const char *p = getenv("PORTHUB_DRIVER_STATUS");
    if (!p || !*p) return;
    if (FILE *f = fopen(p, "w")) {
        fprintf(f, "state=%s\n", state ? state : "");
        fprintf(f, "requested=%s\n", clean(g_driverLib.c_str()).c_str());
        fprintf(f, "dir=%s\n", clean(g_driverDir.c_str()).c_str());
        if (!used.empty()) fprintf(f, "used=%s\n", clean(used.c_str()).c_str());
        if (!error.empty()) fprintf(f, "error=%s\n", clean(error.c_str()).c_str());
        fflush(f);
        fclose(f);
    }
}

bool isProxyHandle(void *h) { return h && dlsym(h, "porthub_vulkan_proxy_marker") != nullptr; }

// Abre el Vulkan de Android en un namespace de AdrenoTools (con sus hooks), o directamente si no hay hooks.
bool openSystemLocked() {
    if (!g_hooksDir.empty()) {
        void *h = adrenotools_open_libvulkan(
            RTLD_NOW, 0, nullptr, g_hooksDir.c_str(), nullptr, nullptr, nullptr, nullptr);
        if (h && !isProxyHandle(h)) {
            g_lib = h;
            g_gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(g_lib, "vkGetInstanceProcAddr"));
            g_gdpa = reinterpret_cast<PFN_vkGetDeviceProcAddr>(dlsym(g_lib, "vkGetDeviceProcAddr"));
            if (g_gipa) return true;
            g_lib = nullptr;
            g_gipa = nullptr;
            g_gdpa = nullptr;
        } else if (h) {
            LOGW("%s", "AdrenoTools returned PortHub's own proxy as the system driver");
        }
    }
    void *h = dlopen("/system/lib64/libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (h && !isProxyHandle(h)) {
        g_lib = h;
        g_gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(g_lib, "vkGetInstanceProcAddr"));
        g_gdpa = reinterpret_cast<PFN_vkGetDeviceProcAddr>(dlsym(g_lib, "vkGetDeviceProcAddr"));
        if (g_gipa) return true;
        LOGW("%s", "Android's libvulkan.so has no vkGetInstanceProcAddr");
    } else if (h) {
        LOGW("%s", "/system/lib64/libvulkan.so resolved to PortHub's proxy");
    }
    g_lib = nullptr;
    g_gipa = nullptr;
    g_gdpa = nullptr;
    return false;
}

// Directorio de los hooks: el indicado por el runner, o el de esta misma librería (nativeLibraryDir).
std::string hooksDirFromEnvOrSelf() {
    const char *hooks = getenv("PORTHUB_DRIVER_HOOKS");
    if (hooks && *hooks) return trimSlash(hooks);
    Dl_info info{};
    if (dladdr(reinterpret_cast<void *>(&hooksDirFromEnvOrSelf), &info) && info.dli_fname) {
        std::string path(info.dli_fname);
        size_t slash = path.find_last_of('/');
        if (slash != std::string::npos) return path.substr(0, slash);
    }
    return {};
}

void openVulkanLocked() {
    if (g_opened) return;
    g_opened = true;
    g_hooksDir = hooksDirFromEnvOrSelf();
    const char *dir = getenv("PORTHUB_DRIVER_DIR");
    const char *lib = getenv("PORTHUB_DRIVER_LIB");
    if (dir && *dir && lib && *lib) {
        g_customRequested = true;
        g_driverDir = trimSlash(dir);
        g_driverLib = lib;
        g_customFile = withSlash(g_driverDir) + g_driverLib;
        if (g_hooksDir.empty()) {
            LOGW("%s", "no hooks directory for the custom Vulkan driver; using Android's driver");
            openSystemLocked();
            writeStatus("fallback", "hooks directory not available", "");
            return;
        }
        void *h = adrenotools_open_libvulkan(
            RTLD_NOW, ADRENOTOOLS_DRIVER_CUSTOM, nullptr, g_hooksDir.c_str(),
            withSlash(g_driverDir).c_str(), g_driverLib.c_str(), nullptr, nullptr);
        if (h && !isProxyHandle(h)) {
            g_lib = h;
            g_customPending = true;
            g_gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(g_lib, "vkGetInstanceProcAddr"));
            g_gdpa = reinterpret_cast<PFN_vkGetDeviceProcAddr>(dlsym(g_lib, "vkGetDeviceProcAddr"));
            // El ICD aún no está cargado: el hook lo abre durante vkCreateInstance.
            LOGI("custom Vulkan driver requested (loaded on first use): %s", g_customFile.c_str());
            if (!g_gipa) {
                LOGW("%s", "custom driver handle has no vkGetInstanceProcAddr; using Android's driver");
                g_customPending = false;
                g_lib = nullptr;
                openSystemLocked();
                writeStatus("fallback", "custom driver has no vkGetInstanceProcAddr", "");
            }
            return;
        }
        if (h) LOGW("%s", "AdrenoTools returned PortHub's own proxy as the custom driver");
        LOGW("could not open custom Vulkan driver %s; using Android's driver", g_customFile.c_str());
        g_customPending = false;
        g_lib = nullptr;
        if (openSystemLocked()) {
            writeStatus("fallback", "could not open custom Vulkan driver", "");
            LOGI("%s", "using Android's Vulkan driver (fallback)");
        } else {
            writeStatus("fallback", "could not open custom Vulkan driver or Android's driver", "");
            LOGW("%s", "could not load Android's libvulkan.so either");
        }
        return;
    }
    if (openSystemLocked()) LOGI("%s", "using Android's Vulkan driver");
    else LOGW("%s", "could not load Android's libvulkan.so");
}

std::string vulkanResultName(VkResult r) {
    switch (r) {
        case VK_SUCCESS: return "VK_SUCCESS";
        case VK_ERROR_OUT_OF_HOST_MEMORY: return "VK_ERROR_OUT_OF_HOST_MEMORY";
        case VK_ERROR_OUT_OF_DEVICE_MEMORY: return "VK_ERROR_OUT_OF_DEVICE_MEMORY";
        case VK_ERROR_INITIALIZATION_FAILED: return "VK_ERROR_INITIALIZATION_FAILED";
        case VK_ERROR_LAYER_NOT_PRESENT: return "VK_ERROR_LAYER_NOT_PRESENT";
        case VK_ERROR_EXTENSION_NOT_PRESENT: return "VK_ERROR_EXTENSION_NOT_PRESENT";
        case VK_ERROR_INCOMPATIBLE_DRIVER: return "VK_ERROR_INCOMPATIBLE_DRIVER";
        default: return "VkResult " + std::to_string(static_cast<int>(r));
    }
}

// Nombre legible del driver y GPU reales de una instancia ya creada. count=0 si no enumera dispositivos.
std::string physicalDeviceName(VkInstance instance, uint32_t *countOut) {
    *countOut = 0;
    if (!instance || !g_gipa) return {};
    auto enumerate = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(
        g_gipa(instance, "vkEnumeratePhysicalDevices"));
    auto properties = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(
        g_gipa(instance, "vkGetPhysicalDeviceProperties"));
    if (!enumerate || !properties) return {};
    uint32_t count = 0;
    if (enumerate(instance, &count, nullptr) != VK_SUCCESS || count == 0) return {};
    VkPhysicalDevice devices[8];
    uint32_t asked = count < 8 ? count : 8;
    if (enumerate(instance, &asked, devices) != VK_SUCCESS) return {};
    *countOut = asked;
    if (asked == 0) return {};
    VkPhysicalDeviceProperties props{};
    properties(devices[0], &props);
    std::string dev = clean(props.deviceName, VK_MAX_PHYSICAL_DEVICE_NAME_SIZE);
    std::string dn;
    auto props2 = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(
        g_gipa(instance, "vkGetPhysicalDeviceProperties2"));
    if (props2) {
        VkPhysicalDeviceDriverProperties driver = {};
        driver.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES;
        VkPhysicalDeviceProperties2 all = {};
        all.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
        all.pNext = &driver;
        props2(devices[0], &all);
        dn = clean(driver.driverName, VK_MAX_DRIVER_NAME_SIZE);
    }
    if (dn.empty()) return dev;
    if (dev.empty() || dev == dn) return dn;
    return dn + " (" + dev + ")";
}

void *resolveGlobal(const char *name);
template <typename T>
T fn(const char *name) { return reinterpret_cast<T>(resolveGlobal(name)); }

bool isOurs(const char *name) {
    if (!name) return false;
    return !strcmp(name, "vkGetInstanceProcAddr") || !strcmp(name, "vkGetDeviceProcAddr") ||
           !strcmp(name, "vkCreateInstance");
}

// Si el driver personalizado pedido se cargó e inicializó de verdad, lo marca como usado. Si no, tira la
// instancia creada (si la hubo) y vuelve a crearla con el Vulkan de Android, dejando el fallo en el estado.
VkResult finishCustomCreate(VkResult result, const VkInstanceCreateInfo *createInfo,
                            const VkAllocationCallbacks *allocator, VkInstance *instance) {
    uint32_t devices = 0;
    std::string used;
    bool mapped = false;
    if (result == VK_SUCCESS) {
        // Enumerar los dispositivos obliga al loader a abrir el ICD si aún no lo había hecho.
        used = physicalDeviceName(*instance, &devices);
        mapped = mappedFile(g_customFile);
    }
    if (result == VK_SUCCESS && mapped && devices > 0) {
        g_customPending = false;
        g_customActive = true;
        LOGI("custom Vulkan driver initialized: %s (%u device%s)", used.c_str(), devices, devices == 1 ? "" : "s");
        writeUsed(used);
        writeStatus("custom", "", used);
        return result;
    }
    std::string error;
    if (result != VK_SUCCESS) error = "vkCreateInstance failed: " + vulkanResultName(result);
    else if (!mapped) error = "custom driver was not loaded (hook fell back to Android's driver)";
    else error = "custom driver initialized but enumerated no Vulkan devices";
    LOGW("custom Vulkan driver failed: %s; falling back to Android's driver", error.c_str());
    if (result == VK_SUCCESS && instance && *instance) {
        auto destroy = reinterpret_cast<PFN_vkDestroyInstance>(g_gipa(*instance, "vkDestroyInstance"));
        if (destroy) destroy(*instance, allocator);
        *instance = VK_NULL_HANDLE;
    }
    g_customPending = false;
    g_customActive = false;
    // Se abandona el handle anterior sin dlclose: el namespace de AdrenoTools puede seguir referenciado por
    // los hooks y cerrarlo durante la inicialización no es seguro. Es un único handle por proceso.
    g_lib = nullptr;
    g_gipa = nullptr;
    g_gdpa = nullptr;
    if (!openSystemLocked()) {
        writeStatus("fallback", error + "; could not open Android's driver", "");
        return VK_ERROR_INITIALIZATION_FAILED;
    }
    auto create = reinterpret_cast<PFN_vkCreateInstance>(g_gipa(nullptr, "vkCreateInstance"));
    if (!create) {
        writeStatus("fallback", error + "; Android's driver has no vkCreateInstance", "");
        return VK_ERROR_INITIALIZATION_FAILED;
    }
    VkResult retry = create(createInfo, allocator, instance);
    if (retry == VK_SUCCESS) {
        writeStatus("fallback", error, "");
        LOGI("%s", "using Android's Vulkan driver (fallback)");
    } else {
        writeStatus("fallback", error + "; fallback vkCreateInstance failed: " + vulkanResultName(retry), "");
        LOGW("fallback vkCreateInstance failed: %s", vulkanResultName(retry).c_str());
    }
    return retry;
}

void *resolveGlobal(const char *name) {
    if (!name) return nullptr;
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    openVulkanLocked();
    if (!g_lib) return nullptr;
    void *p = dlsym(g_lib, name);
    if (!p && g_gipa) p = reinterpret_cast<void *>(g_gipa(nullptr, name));
    return p;
}
} // namespace

extern "C" {

__attribute__((visibility("default"))) int porthub_vulkan_proxy_marker() { return 1; }

__attribute__((visibility("default"))) VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance instance, const char *pName) {
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    openVulkanLocked();
    if (pName) {
        if (!strcmp(pName, "vkGetInstanceProcAddr")) return reinterpret_cast<PFN_vkVoidFunction>(&vkGetInstanceProcAddr);
        if (!strcmp(pName, "vkGetDeviceProcAddr")) return reinterpret_cast<PFN_vkVoidFunction>(&vkGetDeviceProcAddr);
        if (!strcmp(pName, "vkCreateInstance")) return reinterpret_cast<PFN_vkVoidFunction>(&vkCreateInstance);
    }
    if (!g_gipa) return nullptr;
    return g_gipa(instance, pName);
}

__attribute__((visibility("default"))) VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(VkDevice device, const char *pName) {
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    openVulkanLocked();
    if (!pName) return nullptr;
    if (!strcmp(pName, "vkGetDeviceProcAddr")) return reinterpret_cast<PFN_vkVoidFunction>(&vkGetDeviceProcAddr);
    if (g_gdpa) return g_gdpa(device, pName);
    if (g_gipa) return g_gipa(nullptr, pName);
    return nullptr;
}

__attribute__((visibility("default"))) VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceVersion(uint32_t *pApiVersion) {
    auto f = fn<PFN_vkEnumerateInstanceVersion>("vkEnumerateInstanceVersion");
    if (f) return f(pApiVersion);
    if (pApiVersion) *pApiVersion = VK_API_VERSION_1_0;
    return VK_SUCCESS;
}

__attribute__((visibility("default"))) VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceExtensionProperties(const char *pLayerName, uint32_t *pPropertyCount, VkExtensionProperties *pProperties) {
    auto f = fn<PFN_vkEnumerateInstanceExtensionProperties>("vkEnumerateInstanceExtensionProperties");
    return f ? f(pLayerName, pPropertyCount, pProperties) : VK_ERROR_INITIALIZATION_FAILED;
}

__attribute__((visibility("default"))) VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceLayerProperties(uint32_t *pPropertyCount, VkLayerProperties *pProperties) {
    auto f = fn<PFN_vkEnumerateInstanceLayerProperties>("vkEnumerateInstanceLayerProperties");
    return f ? f(pPropertyCount, pProperties) : VK_ERROR_INITIALIZATION_FAILED;
}

__attribute__((visibility("default"))) VKAPI_ATTR VkResult VKAPI_CALL vkCreateInstance(const VkInstanceCreateInfo *pCreateInfo, const VkAllocationCallbacks *pAllocator, VkInstance *pInstance) {
    std::lock_guard<std::recursive_mutex> lock(g_lock);
    openVulkanLocked();
    if (!g_gipa) return VK_ERROR_INITIALIZATION_FAILED;
    auto f = reinterpret_cast<PFN_vkCreateInstance>(g_gipa(nullptr, "vkCreateInstance"));
    if (!f) return VK_ERROR_INITIALIZATION_FAILED;
    VkResult r = f(pCreateInfo, pAllocator, pInstance);
    if (g_customPending) return finishCustomCreate(r, pCreateInfo, pAllocator, pInstance);
    return r;
}

__attribute__((visibility("default"))) VKAPI_ATTR void VKAPI_CALL vkDestroyInstance(VkInstance instance, const VkAllocationCallbacks *pAllocator) {
    auto f = fn<PFN_vkDestroyInstance>("vkDestroyInstance");
    if (f) f(instance, pAllocator);
}

__attribute__((visibility("default"))) VKAPI_ATTR VkResult VKAPI_CALL vkAcquireNextImageKHR(VkDevice device, VkSwapchainKHR swapchain, uint64_t timeout, VkSemaphore semaphore, VkFence fence, uint32_t *pImageIndex) {
    auto f = fn<PFN_vkAcquireNextImageKHR>("vkAcquireNextImageKHR");
    return f ? f(device, swapchain, timeout, semaphore, fence, pImageIndex) : VK_ERROR_INITIALIZATION_FAILED;
}

__attribute__((visibility("default"))) VKAPI_ATTR VkResult VKAPI_CALL vkQueueSubmit(VkQueue queue, uint32_t submitCount, const VkSubmitInfo *pSubmits, VkFence fence) {
    auto f = fn<PFN_vkQueueSubmit>("vkQueueSubmit");
    return f ? f(queue, submitCount, pSubmits, fence) : VK_ERROR_INITIALIZATION_FAILED;
}

__attribute__((visibility("default"))) VKAPI_ATTR VkResult VKAPI_CALL vkQueuePresentKHR(VkQueue queue, const VkPresentInfoKHR *pPresentInfo) {
    auto f = fn<PFN_vkQueuePresentKHR>("vkQueuePresentKHR");
    return f ? f(queue, pPresentInfo) : VK_ERROR_INITIALIZATION_FAILED;
}

} // extern "C"
