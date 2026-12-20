#pragma once
#include <vulkan/vulkan_core.h>
#include <vulkan/vulkan_android.h>
#ifdef HADES_VK_DYNAMIC
#include "vkload.h"
#endif

// The host owns the reference until hades_set_window(NULL) returns.
void hades_set_window(struct ANativeWindow *window);
// Returns a Box64 guest entry point, or NULL for commands outside this adapter.
void *hades_wsi_proc(const char *name);

VkResult hades_extensions(const char *, uint32_t *, VkExtensionProperties *);
VkResult hades_instance(const VkInstanceCreateInfo *, const VkAllocationCallbacks *, VkInstance *);
VkResult hades_surface(struct ANativeWindow *, VkInstance, const VkBaseInStructure *, VkSurfaceKHR *);
