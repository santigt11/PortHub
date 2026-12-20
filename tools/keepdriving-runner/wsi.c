#include "wsi.h"
#include <stdlib.h>
#include <string.h>

static const char win32[] = "VK_KHR_win32_surface";
static const char android[] = VK_KHR_ANDROID_SURFACE_EXTENSION_NAME;

// The renderer probes extensions before building the enabled list. Both sides
// of that negotiation must agree, including the short-buffer enumeration case.
VkResult hades_extensions(const char *layer, uint32_t *count, VkExtensionProperties *props)
{
    VkResult result = vkEnumerateInstanceExtensionProperties(layer, count, props);
    if (props && (result == VK_SUCCESS || result == VK_INCOMPLETE)) {
        for (uint32_t i = 0; i < *count; ++i) {
            if (!strcmp(props[i].extensionName, android)) {
                memcpy(props[i].extensionName, win32, sizeof win32);
                props[i].specVersion = 6; // VK_KHR_win32_surface
            }
        }
    }
    return result;
}

VkResult hades_instance(const VkInstanceCreateInfo *info, const VkAllocationCallbacks *guest,
                        VkInstance *out)
{
    // x86 callback pointers cannot be invoked by the Android driver. Use the
    // driver allocator consistently for creation and destruction.
    (void)guest;
    if (!info || !out) return VK_ERROR_INITIALIZATION_FAILED;
    // Debug messenger callbacks in a guest pNext need a separate ABI bridge.
    if (info->pNext) return VK_ERROR_FEATURE_NOT_PRESENT;
    VkInstanceCreateInfo local = *info;
    uint32_t n = info->enabledExtensionCount;
    const char **names = n ? calloc(n, sizeof *names) : NULL;
    if (n && !names) return VK_ERROR_OUT_OF_HOST_MEMORY;
    for (uint32_t i = 0; i < n; ++i) {
        const char *name = info->ppEnabledExtensionNames[i];
        names[i] = !strcmp(name, win32) ? android : name;
    }
    local.ppEnabledExtensionNames = names;
    VkResult result = vkCreateInstance(&local, NULL, out);
    free(names);
    return result;
}

VkResult hades_surface(struct ANativeWindow *window, VkInstance instance,
                       const VkBaseInStructure *guest, VkSurfaceKHR *out)
{
    if (!window) return VK_ERROR_SURFACE_LOST_KHR;
    if (!guest || guest->sType != VK_STRUCTURE_TYPE_WIN32_SURFACE_CREATE_INFO_KHR || !out)
        return VK_ERROR_INITIALIZATION_FAILED;
    if (guest->pNext) return VK_ERROR_FEATURE_NOT_PRESENT;
    // Never reinterpret HWND or HINSTANCE as an Android object.
    VkAndroidSurfaceCreateInfoKHR info = {
        .sType = VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR,
        .window = window,
    };
    return vkCreateAndroidSurfaceKHR(instance, &info, NULL, out);
}
