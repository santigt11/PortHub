#include "wsi.h"
#include "../unity-runner/il2cpp/src/bx.h"
#include <android/native_window.h>
#include <string.h>

static pthread_mutex_t window_lock = PTHREAD_MUTEX_INITIALIZER;
static ANativeWindow *current;

void hades_set_window(ANativeWindow *window)
{
    pthread_mutex_lock(&window_lock);
    current = window;
    pthread_mutex_unlock(&window_lock);
}

static VkResult create_surface(VkInstance instance, const VkBaseInStructure *info,
                               const VkAllocationCallbacks *guest, VkSurfaceKHR *out)
{
    (void)guest;
    pthread_mutex_lock(&window_lock);
    ANativeWindow *window = current;
    if (window) ANativeWindow_acquire(window);
    pthread_mutex_unlock(&window_lock);
    VkResult result = hades_surface(window, instance, info, out);
    if (window) ANativeWindow_release(window);
    return result;
}

static void destroy_surface(VkInstance instance, VkSurfaceKHR surface, const VkAllocationCallbacks *guest)
{
    (void)guest;
    vkDestroySurfaceKHR(instance, surface, NULL);
}

static void destroy_instance(VkInstance instance, const VkAllocationCallbacks *guest)
{
    (void)guest;
    vkDestroyInstance(instance, NULL);
}

// Android WSI requires presentation support for every queue family.
static VkBool32 presentation(VkPhysicalDevice device, uint32_t family)
{
    (void)device;
    (void)family;
    return VK_TRUE;
}

// Only integer/pointer arguments here. Keep the import records alive as long
// as Box64 can call them. Never hand an ARM function pointer to guest code.
#define ENTRY(name, fn) {{"vulkan-1.dll", #name, (void *)(fn), 0}, NULL}
static struct { bx_import_t im; void *bridge; } entries[] = {
    ENTRY(vkEnumerateInstanceExtensionProperties, hades_extensions),
    ENTRY(vkCreateInstance, hades_instance),
    ENTRY(vkDestroyInstance, destroy_instance),
    ENTRY(vkCreateWin32SurfaceKHR, create_surface),
    ENTRY(vkDestroySurfaceKHR, destroy_surface),
    ENTRY(vkGetPhysicalDeviceWin32PresentationSupportKHR, presentation),
    ENTRY(vkGetPhysicalDeviceSurfaceSupportKHR, vkGetPhysicalDeviceSurfaceSupportKHR),
    ENTRY(vkGetPhysicalDeviceSurfaceCapabilitiesKHR, vkGetPhysicalDeviceSurfaceCapabilitiesKHR),
    ENTRY(vkGetPhysicalDeviceSurfaceFormatsKHR, vkGetPhysicalDeviceSurfaceFormatsKHR),
    ENTRY(vkGetPhysicalDeviceSurfacePresentModesKHR, vkGetPhysicalDeviceSurfacePresentModesKHR),
};

void *hades_wsi_proc(const char *name)
{
    static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
    if (!name) return NULL;
    for (size_t i = 0; i < sizeof entries / sizeof entries[0]; ++i) {
        if (strcmp(name, entries[i].im.name)) continue;
        pthread_mutex_lock(&lock);
        if (!entries[i].bridge) entries[i].bridge = bx_import_bridge(&entries[i].im);
        void *bridge = entries[i].bridge;
        pthread_mutex_unlock(&lock);
        return bridge;
    }
    return NULL;
}
