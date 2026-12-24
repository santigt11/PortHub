#define _GNU_SOURCE
#include "vkload.h"
#include <dlfcn.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <adrenotools/driver.h>

PFN_vkAcquireNextImageKHR vkAcquireNextImageKHR;
PFN_vkAllocateCommandBuffers vkAllocateCommandBuffers;
PFN_vkAllocateDescriptorSets vkAllocateDescriptorSets;
PFN_vkAllocateMemory vkAllocateMemory;
PFN_vkBeginCommandBuffer vkBeginCommandBuffer;
PFN_vkBindBufferMemory vkBindBufferMemory;
PFN_vkBindImageMemory vkBindImageMemory;
PFN_vkCmdBeginRenderPass vkCmdBeginRenderPass;
PFN_vkCmdBindDescriptorSets vkCmdBindDescriptorSets;
PFN_vkCmdBindIndexBuffer vkCmdBindIndexBuffer;
PFN_vkCmdBindPipeline vkCmdBindPipeline;
PFN_vkCmdBindVertexBuffers vkCmdBindVertexBuffers;
PFN_vkCmdBlitImage vkCmdBlitImage;
PFN_vkCmdClearColorImage vkCmdClearColorImage;
PFN_vkCmdClearDepthStencilImage vkCmdClearDepthStencilImage;
PFN_vkCmdCopyBuffer vkCmdCopyBuffer;
PFN_vkCmdCopyBufferToImage vkCmdCopyBufferToImage;
PFN_vkCmdCopyImage vkCmdCopyImage;
PFN_vkCmdCopyImageToBuffer vkCmdCopyImageToBuffer;
PFN_vkCmdDispatch vkCmdDispatch;
PFN_vkCmdDraw vkCmdDraw;
PFN_vkCmdDrawIndexed vkCmdDrawIndexed;
PFN_vkCmdEndRenderPass vkCmdEndRenderPass;
PFN_vkCmdFillBuffer vkCmdFillBuffer;
PFN_vkCmdPipelineBarrier vkCmdPipelineBarrier;
PFN_vkCmdPushConstants vkCmdPushConstants;
PFN_vkCmdSetScissor vkCmdSetScissor;
PFN_vkCmdSetViewport vkCmdSetViewport;
PFN_vkCmdUpdateBuffer vkCmdUpdateBuffer;
PFN_vkCreateAndroidSurfaceKHR vkCreateAndroidSurfaceKHR;
PFN_vkCreateBuffer vkCreateBuffer;
PFN_vkCreateBufferView vkCreateBufferView;
PFN_vkCreateCommandPool vkCreateCommandPool;
PFN_vkCreateDescriptorPool vkCreateDescriptorPool;
PFN_vkCreateDescriptorSetLayout vkCreateDescriptorSetLayout;
PFN_vkCreateDescriptorUpdateTemplate vkCreateDescriptorUpdateTemplate;
PFN_vkCreateDevice vkCreateDevice;
PFN_vkCreateEvent vkCreateEvent;
PFN_vkCreateFence vkCreateFence;
PFN_vkCreateFramebuffer vkCreateFramebuffer;
PFN_vkCreateGraphicsPipelines vkCreateGraphicsPipelines;
PFN_vkCreateImage vkCreateImage;
PFN_vkCreateImageView vkCreateImageView;
PFN_vkCreateInstance vkCreateInstance;
PFN_vkCreatePipelineCache vkCreatePipelineCache;
PFN_vkCreatePipelineLayout vkCreatePipelineLayout;
PFN_vkCreateQueryPool vkCreateQueryPool;
PFN_vkCreateRenderPass vkCreateRenderPass;
PFN_vkCreateSampler vkCreateSampler;
PFN_vkCreateSemaphore vkCreateSemaphore;
PFN_vkCreateShaderModule vkCreateShaderModule;
PFN_vkCreateSwapchainKHR vkCreateSwapchainKHR;
PFN_vkDestroyBuffer vkDestroyBuffer;
PFN_vkDestroyBufferView vkDestroyBufferView;
PFN_vkDestroyCommandPool vkDestroyCommandPool;
PFN_vkDestroyDescriptorPool vkDestroyDescriptorPool;
PFN_vkDestroyDescriptorSetLayout vkDestroyDescriptorSetLayout;
PFN_vkDestroyDescriptorUpdateTemplate vkDestroyDescriptorUpdateTemplate;
PFN_vkDestroyDevice vkDestroyDevice;
PFN_vkDestroyEvent vkDestroyEvent;
PFN_vkDestroyFence vkDestroyFence;
PFN_vkDestroyFramebuffer vkDestroyFramebuffer;
PFN_vkDestroyImage vkDestroyImage;
PFN_vkDestroyImageView vkDestroyImageView;
PFN_vkDestroyInstance vkDestroyInstance;
PFN_vkDestroyPipeline vkDestroyPipeline;
PFN_vkDestroyPipelineCache vkDestroyPipelineCache;
PFN_vkDestroyPipelineLayout vkDestroyPipelineLayout;
PFN_vkDestroyQueryPool vkDestroyQueryPool;
PFN_vkDestroyRenderPass vkDestroyRenderPass;
PFN_vkDestroySampler vkDestroySampler;
PFN_vkDestroySemaphore vkDestroySemaphore;
PFN_vkDestroyShaderModule vkDestroyShaderModule;
PFN_vkDestroySurfaceKHR vkDestroySurfaceKHR;
PFN_vkDestroySwapchainKHR vkDestroySwapchainKHR;
PFN_vkDeviceWaitIdle vkDeviceWaitIdle;
PFN_vkEndCommandBuffer vkEndCommandBuffer;
PFN_vkEnumerateDeviceExtensionProperties vkEnumerateDeviceExtensionProperties;
PFN_vkEnumerateDeviceLayerProperties vkEnumerateDeviceLayerProperties;
PFN_vkEnumerateInstanceExtensionProperties vkEnumerateInstanceExtensionProperties;
PFN_vkEnumerateInstanceLayerProperties vkEnumerateInstanceLayerProperties;
PFN_vkEnumerateInstanceVersion vkEnumerateInstanceVersion;
PFN_vkEnumeratePhysicalDeviceGroups vkEnumeratePhysicalDeviceGroups;
PFN_vkEnumeratePhysicalDevices vkEnumeratePhysicalDevices;
PFN_vkFlushMappedMemoryRanges vkFlushMappedMemoryRanges;
PFN_vkFreeCommandBuffers vkFreeCommandBuffers;
PFN_vkFreeDescriptorSets vkFreeDescriptorSets;
PFN_vkFreeMemory vkFreeMemory;
PFN_vkGetBufferMemoryRequirements vkGetBufferMemoryRequirements;
PFN_vkGetBufferMemoryRequirements2 vkGetBufferMemoryRequirements2;
PFN_vkGetDeviceProcAddr vkGetDeviceProcAddr;
PFN_vkGetDeviceQueue vkGetDeviceQueue;
PFN_vkGetDeviceQueue2 vkGetDeviceQueue2;
PFN_vkGetFenceStatus vkGetFenceStatus;
PFN_vkGetImageMemoryRequirements vkGetImageMemoryRequirements;
PFN_vkGetImageMemoryRequirements2 vkGetImageMemoryRequirements2;
PFN_vkGetInstanceProcAddr vkGetInstanceProcAddr;
PFN_vkGetPhysicalDeviceFeatures vkGetPhysicalDeviceFeatures;
PFN_vkGetPhysicalDeviceFeatures2 vkGetPhysicalDeviceFeatures2;
PFN_vkGetPhysicalDeviceFormatProperties vkGetPhysicalDeviceFormatProperties;
PFN_vkGetPhysicalDeviceFormatProperties2 vkGetPhysicalDeviceFormatProperties2;
PFN_vkGetPhysicalDeviceImageFormatProperties vkGetPhysicalDeviceImageFormatProperties;
PFN_vkGetPhysicalDeviceImageFormatProperties2 vkGetPhysicalDeviceImageFormatProperties2;
PFN_vkGetPhysicalDeviceMemoryProperties vkGetPhysicalDeviceMemoryProperties;
PFN_vkGetPhysicalDeviceMemoryProperties2 vkGetPhysicalDeviceMemoryProperties2;
PFN_vkGetPhysicalDeviceProperties vkGetPhysicalDeviceProperties;
PFN_vkGetPhysicalDeviceProperties2 vkGetPhysicalDeviceProperties2;
PFN_vkGetPhysicalDeviceQueueFamilyProperties vkGetPhysicalDeviceQueueFamilyProperties;
PFN_vkGetPhysicalDeviceQueueFamilyProperties2 vkGetPhysicalDeviceQueueFamilyProperties2;
PFN_vkGetPhysicalDeviceSparseImageFormatProperties vkGetPhysicalDeviceSparseImageFormatProperties;
PFN_vkGetPhysicalDeviceSparseImageFormatProperties2 vkGetPhysicalDeviceSparseImageFormatProperties2;
PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR vkGetPhysicalDeviceSurfaceCapabilitiesKHR;
PFN_vkGetPhysicalDeviceSurfaceFormatsKHR vkGetPhysicalDeviceSurfaceFormatsKHR;
PFN_vkGetPhysicalDeviceSurfacePresentModesKHR vkGetPhysicalDeviceSurfacePresentModesKHR;
PFN_vkGetPhysicalDeviceSurfaceSupportKHR vkGetPhysicalDeviceSurfaceSupportKHR;
PFN_vkGetPipelineCacheData vkGetPipelineCacheData;
PFN_vkGetSwapchainImagesKHR vkGetSwapchainImagesKHR;
PFN_vkInvalidateMappedMemoryRanges vkInvalidateMappedMemoryRanges;
PFN_vkMapMemory vkMapMemory;
PFN_vkQueuePresentKHR vkQueuePresentKHR;
PFN_vkQueueSubmit vkQueueSubmit;
PFN_vkQueueWaitIdle vkQueueWaitIdle;
PFN_vkResetCommandBuffer vkResetCommandBuffer;
PFN_vkResetCommandPool vkResetCommandPool;
PFN_vkResetDescriptorPool vkResetDescriptorPool;
PFN_vkResetFences vkResetFences;
PFN_vkUnmapMemory vkUnmapMemory;
PFN_vkUpdateDescriptorSets vkUpdateDescriptorSets;
PFN_vkUpdateDescriptorSetWithTemplate vkUpdateDescriptorSetWithTemplate;
PFN_vkWaitForFences vkWaitForFences;

static void *vk_lib;
static int vk_custom_user;
static char vk_driver_dir[PATH_MAX];
static char vk_driver_lib[NAME_MAX + 1];
int hades_vk_using_custom(void) { return vk_custom_user; }
int hades_vk_ready(void) { return vk_lib != NULL; }

static const char *alias_core(const char *name)
{
    static const struct { const char *alias, *core; } aliases[] = {
        {"vkGetPhysicalDeviceFeatures2KHR", "vkGetPhysicalDeviceFeatures2"},
        {"vkGetPhysicalDeviceProperties2KHR", "vkGetPhysicalDeviceProperties2"},
        {"vkGetPhysicalDeviceMemoryProperties2KHR", "vkGetPhysicalDeviceMemoryProperties2"},
        {"vkGetPhysicalDeviceFormatProperties2KHR", "vkGetPhysicalDeviceFormatProperties2"},
        {"vkGetPhysicalDeviceQueueFamilyProperties2KHR", "vkGetPhysicalDeviceQueueFamilyProperties2"},
        {"vkCreateDescriptorUpdateTemplateKHR", "vkCreateDescriptorUpdateTemplate"},
        {"vkDestroyDescriptorUpdateTemplateKHR", "vkDestroyDescriptorUpdateTemplate"},
        {"vkUpdateDescriptorSetWithTemplateKHR", "vkUpdateDescriptorSetWithTemplate"},
        {"vkGetBufferMemoryRequirements2KHR", "vkGetBufferMemoryRequirements2"},
        {"vkGetImageMemoryRequirements2KHR", "vkGetImageMemoryRequirements2"},
    };
    for (size_t i = 0; i < sizeof aliases / sizeof aliases[0]; ++i)
        if (!strcmp(name, aliases[i].alias)) return aliases[i].core;
    return NULL;
}

void *hades_vk_lookup(const char *name)
{
    if (!name) return NULL;
    hades_vk_ensure();
    if (!vk_lib) return NULL;
    void *p = dlsym(vk_lib, name);
    if (!p) {
        const char *core = alias_core(name);
        if (core) p = dlsym(vk_lib, core);
    }
    return p;
}

static void load_symbols(void *lib)
{

    vkAcquireNextImageKHR = (PFN_vkAcquireNextImageKHR)dlsym(lib, "vkAcquireNextImageKHR");
    vkAllocateCommandBuffers = (PFN_vkAllocateCommandBuffers)dlsym(lib, "vkAllocateCommandBuffers");
    vkAllocateDescriptorSets = (PFN_vkAllocateDescriptorSets)dlsym(lib, "vkAllocateDescriptorSets");
    vkAllocateMemory = (PFN_vkAllocateMemory)dlsym(lib, "vkAllocateMemory");
    vkBeginCommandBuffer = (PFN_vkBeginCommandBuffer)dlsym(lib, "vkBeginCommandBuffer");
    vkBindBufferMemory = (PFN_vkBindBufferMemory)dlsym(lib, "vkBindBufferMemory");
    vkBindImageMemory = (PFN_vkBindImageMemory)dlsym(lib, "vkBindImageMemory");
    vkCmdBeginRenderPass = (PFN_vkCmdBeginRenderPass)dlsym(lib, "vkCmdBeginRenderPass");
    vkCmdBindDescriptorSets = (PFN_vkCmdBindDescriptorSets)dlsym(lib, "vkCmdBindDescriptorSets");
    vkCmdBindIndexBuffer = (PFN_vkCmdBindIndexBuffer)dlsym(lib, "vkCmdBindIndexBuffer");
    vkCmdBindPipeline = (PFN_vkCmdBindPipeline)dlsym(lib, "vkCmdBindPipeline");
    vkCmdBindVertexBuffers = (PFN_vkCmdBindVertexBuffers)dlsym(lib, "vkCmdBindVertexBuffers");
    vkCmdBlitImage = (PFN_vkCmdBlitImage)dlsym(lib, "vkCmdBlitImage");
    vkCmdClearColorImage = (PFN_vkCmdClearColorImage)dlsym(lib, "vkCmdClearColorImage");
    vkCmdClearDepthStencilImage = (PFN_vkCmdClearDepthStencilImage)dlsym(lib, "vkCmdClearDepthStencilImage");
    vkCmdCopyBuffer = (PFN_vkCmdCopyBuffer)dlsym(lib, "vkCmdCopyBuffer");
    vkCmdCopyBufferToImage = (PFN_vkCmdCopyBufferToImage)dlsym(lib, "vkCmdCopyBufferToImage");
    vkCmdCopyImage = (PFN_vkCmdCopyImage)dlsym(lib, "vkCmdCopyImage");
    vkCmdCopyImageToBuffer = (PFN_vkCmdCopyImageToBuffer)dlsym(lib, "vkCmdCopyImageToBuffer");
    vkCmdDispatch = (PFN_vkCmdDispatch)dlsym(lib, "vkCmdDispatch");
    vkCmdDraw = (PFN_vkCmdDraw)dlsym(lib, "vkCmdDraw");
    vkCmdDrawIndexed = (PFN_vkCmdDrawIndexed)dlsym(lib, "vkCmdDrawIndexed");
    vkCmdEndRenderPass = (PFN_vkCmdEndRenderPass)dlsym(lib, "vkCmdEndRenderPass");
    vkCmdFillBuffer = (PFN_vkCmdFillBuffer)dlsym(lib, "vkCmdFillBuffer");
    vkCmdPipelineBarrier = (PFN_vkCmdPipelineBarrier)dlsym(lib, "vkCmdPipelineBarrier");
    vkCmdPushConstants = (PFN_vkCmdPushConstants)dlsym(lib, "vkCmdPushConstants");
    vkCmdSetScissor = (PFN_vkCmdSetScissor)dlsym(lib, "vkCmdSetScissor");
    vkCmdSetViewport = (PFN_vkCmdSetViewport)dlsym(lib, "vkCmdSetViewport");
    vkCmdUpdateBuffer = (PFN_vkCmdUpdateBuffer)dlsym(lib, "vkCmdUpdateBuffer");
    vkCreateAndroidSurfaceKHR = (PFN_vkCreateAndroidSurfaceKHR)dlsym(lib, "vkCreateAndroidSurfaceKHR");
    vkCreateBuffer = (PFN_vkCreateBuffer)dlsym(lib, "vkCreateBuffer");
    vkCreateBufferView = (PFN_vkCreateBufferView)dlsym(lib, "vkCreateBufferView");
    vkCreateCommandPool = (PFN_vkCreateCommandPool)dlsym(lib, "vkCreateCommandPool");
    vkCreateDescriptorPool = (PFN_vkCreateDescriptorPool)dlsym(lib, "vkCreateDescriptorPool");
    vkCreateDescriptorSetLayout = (PFN_vkCreateDescriptorSetLayout)dlsym(lib, "vkCreateDescriptorSetLayout");
    vkCreateDescriptorUpdateTemplate = (PFN_vkCreateDescriptorUpdateTemplate)dlsym(lib, "vkCreateDescriptorUpdateTemplate");
    vkCreateDevice = (PFN_vkCreateDevice)dlsym(lib, "vkCreateDevice");
    vkCreateEvent = (PFN_vkCreateEvent)dlsym(lib, "vkCreateEvent");
    vkCreateFence = (PFN_vkCreateFence)dlsym(lib, "vkCreateFence");
    vkCreateFramebuffer = (PFN_vkCreateFramebuffer)dlsym(lib, "vkCreateFramebuffer");
    vkCreateGraphicsPipelines = (PFN_vkCreateGraphicsPipelines)dlsym(lib, "vkCreateGraphicsPipelines");
    vkCreateImage = (PFN_vkCreateImage)dlsym(lib, "vkCreateImage");
    vkCreateImageView = (PFN_vkCreateImageView)dlsym(lib, "vkCreateImageView");
    vkCreateInstance = (PFN_vkCreateInstance)dlsym(lib, "vkCreateInstance");
    vkCreatePipelineCache = (PFN_vkCreatePipelineCache)dlsym(lib, "vkCreatePipelineCache");
    vkCreatePipelineLayout = (PFN_vkCreatePipelineLayout)dlsym(lib, "vkCreatePipelineLayout");
    vkCreateQueryPool = (PFN_vkCreateQueryPool)dlsym(lib, "vkCreateQueryPool");
    vkCreateRenderPass = (PFN_vkCreateRenderPass)dlsym(lib, "vkCreateRenderPass");
    vkCreateSampler = (PFN_vkCreateSampler)dlsym(lib, "vkCreateSampler");
    vkCreateSemaphore = (PFN_vkCreateSemaphore)dlsym(lib, "vkCreateSemaphore");
    vkCreateShaderModule = (PFN_vkCreateShaderModule)dlsym(lib, "vkCreateShaderModule");
    vkCreateSwapchainKHR = (PFN_vkCreateSwapchainKHR)dlsym(lib, "vkCreateSwapchainKHR");
    vkDestroyBuffer = (PFN_vkDestroyBuffer)dlsym(lib, "vkDestroyBuffer");
    vkDestroyBufferView = (PFN_vkDestroyBufferView)dlsym(lib, "vkDestroyBufferView");
    vkDestroyCommandPool = (PFN_vkDestroyCommandPool)dlsym(lib, "vkDestroyCommandPool");
    vkDestroyDescriptorPool = (PFN_vkDestroyDescriptorPool)dlsym(lib, "vkDestroyDescriptorPool");
    vkDestroyDescriptorSetLayout = (PFN_vkDestroyDescriptorSetLayout)dlsym(lib, "vkDestroyDescriptorSetLayout");
    vkDestroyDescriptorUpdateTemplate = (PFN_vkDestroyDescriptorUpdateTemplate)dlsym(lib, "vkDestroyDescriptorUpdateTemplate");
    vkDestroyDevice = (PFN_vkDestroyDevice)dlsym(lib, "vkDestroyDevice");
    vkDestroyEvent = (PFN_vkDestroyEvent)dlsym(lib, "vkDestroyEvent");
    vkDestroyFence = (PFN_vkDestroyFence)dlsym(lib, "vkDestroyFence");
    vkDestroyFramebuffer = (PFN_vkDestroyFramebuffer)dlsym(lib, "vkDestroyFramebuffer");
    vkDestroyImage = (PFN_vkDestroyImage)dlsym(lib, "vkDestroyImage");
    vkDestroyImageView = (PFN_vkDestroyImageView)dlsym(lib, "vkDestroyImageView");
    vkDestroyInstance = (PFN_vkDestroyInstance)dlsym(lib, "vkDestroyInstance");
    vkDestroyPipeline = (PFN_vkDestroyPipeline)dlsym(lib, "vkDestroyPipeline");
    vkDestroyPipelineCache = (PFN_vkDestroyPipelineCache)dlsym(lib, "vkDestroyPipelineCache");
    vkDestroyPipelineLayout = (PFN_vkDestroyPipelineLayout)dlsym(lib, "vkDestroyPipelineLayout");
    vkDestroyQueryPool = (PFN_vkDestroyQueryPool)dlsym(lib, "vkDestroyQueryPool");
    vkDestroyRenderPass = (PFN_vkDestroyRenderPass)dlsym(lib, "vkDestroyRenderPass");
    vkDestroySampler = (PFN_vkDestroySampler)dlsym(lib, "vkDestroySampler");
    vkDestroySemaphore = (PFN_vkDestroySemaphore)dlsym(lib, "vkDestroySemaphore");
    vkDestroyShaderModule = (PFN_vkDestroyShaderModule)dlsym(lib, "vkDestroyShaderModule");
    vkDestroySurfaceKHR = (PFN_vkDestroySurfaceKHR)dlsym(lib, "vkDestroySurfaceKHR");
    vkDestroySwapchainKHR = (PFN_vkDestroySwapchainKHR)dlsym(lib, "vkDestroySwapchainKHR");
    vkDeviceWaitIdle = (PFN_vkDeviceWaitIdle)dlsym(lib, "vkDeviceWaitIdle");
    vkEndCommandBuffer = (PFN_vkEndCommandBuffer)dlsym(lib, "vkEndCommandBuffer");
    vkEnumerateDeviceExtensionProperties = (PFN_vkEnumerateDeviceExtensionProperties)dlsym(lib, "vkEnumerateDeviceExtensionProperties");
    vkEnumerateDeviceLayerProperties = (PFN_vkEnumerateDeviceLayerProperties)dlsym(lib, "vkEnumerateDeviceLayerProperties");
    vkEnumerateInstanceExtensionProperties = (PFN_vkEnumerateInstanceExtensionProperties)dlsym(lib, "vkEnumerateInstanceExtensionProperties");
    vkEnumerateInstanceLayerProperties = (PFN_vkEnumerateInstanceLayerProperties)dlsym(lib, "vkEnumerateInstanceLayerProperties");
    vkEnumerateInstanceVersion = (PFN_vkEnumerateInstanceVersion)dlsym(lib, "vkEnumerateInstanceVersion");
    vkEnumeratePhysicalDeviceGroups = (PFN_vkEnumeratePhysicalDeviceGroups)dlsym(lib, "vkEnumeratePhysicalDeviceGroups");
    vkEnumeratePhysicalDevices = (PFN_vkEnumeratePhysicalDevices)dlsym(lib, "vkEnumeratePhysicalDevices");
    vkFlushMappedMemoryRanges = (PFN_vkFlushMappedMemoryRanges)dlsym(lib, "vkFlushMappedMemoryRanges");
    vkFreeCommandBuffers = (PFN_vkFreeCommandBuffers)dlsym(lib, "vkFreeCommandBuffers");
    vkFreeDescriptorSets = (PFN_vkFreeDescriptorSets)dlsym(lib, "vkFreeDescriptorSets");
    vkFreeMemory = (PFN_vkFreeMemory)dlsym(lib, "vkFreeMemory");
    vkGetBufferMemoryRequirements = (PFN_vkGetBufferMemoryRequirements)dlsym(lib, "vkGetBufferMemoryRequirements");
    vkGetBufferMemoryRequirements2 = (PFN_vkGetBufferMemoryRequirements2)dlsym(lib, "vkGetBufferMemoryRequirements2");
    vkGetDeviceProcAddr = (PFN_vkGetDeviceProcAddr)dlsym(lib, "vkGetDeviceProcAddr");
    vkGetDeviceQueue = (PFN_vkGetDeviceQueue)dlsym(lib, "vkGetDeviceQueue");
    vkGetDeviceQueue2 = (PFN_vkGetDeviceQueue2)dlsym(lib, "vkGetDeviceQueue2");
    vkGetFenceStatus = (PFN_vkGetFenceStatus)dlsym(lib, "vkGetFenceStatus");
    vkGetImageMemoryRequirements = (PFN_vkGetImageMemoryRequirements)dlsym(lib, "vkGetImageMemoryRequirements");
    vkGetImageMemoryRequirements2 = (PFN_vkGetImageMemoryRequirements2)dlsym(lib, "vkGetImageMemoryRequirements2");
    vkGetInstanceProcAddr = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vkGetInstanceProcAddr");
    vkGetPhysicalDeviceFeatures = (PFN_vkGetPhysicalDeviceFeatures)dlsym(lib, "vkGetPhysicalDeviceFeatures");
    vkGetPhysicalDeviceFeatures2 = (PFN_vkGetPhysicalDeviceFeatures2)dlsym(lib, "vkGetPhysicalDeviceFeatures2");
    vkGetPhysicalDeviceFormatProperties = (PFN_vkGetPhysicalDeviceFormatProperties)dlsym(lib, "vkGetPhysicalDeviceFormatProperties");
    vkGetPhysicalDeviceFormatProperties2 = (PFN_vkGetPhysicalDeviceFormatProperties2)dlsym(lib, "vkGetPhysicalDeviceFormatProperties2");
    vkGetPhysicalDeviceImageFormatProperties = (PFN_vkGetPhysicalDeviceImageFormatProperties)dlsym(lib, "vkGetPhysicalDeviceImageFormatProperties");
    vkGetPhysicalDeviceImageFormatProperties2 = (PFN_vkGetPhysicalDeviceImageFormatProperties2)dlsym(lib, "vkGetPhysicalDeviceImageFormatProperties2");
    vkGetPhysicalDeviceMemoryProperties = (PFN_vkGetPhysicalDeviceMemoryProperties)dlsym(lib, "vkGetPhysicalDeviceMemoryProperties");
    vkGetPhysicalDeviceMemoryProperties2 = (PFN_vkGetPhysicalDeviceMemoryProperties2)dlsym(lib, "vkGetPhysicalDeviceMemoryProperties2");
    vkGetPhysicalDeviceProperties = (PFN_vkGetPhysicalDeviceProperties)dlsym(lib, "vkGetPhysicalDeviceProperties");
    vkGetPhysicalDeviceProperties2 = (PFN_vkGetPhysicalDeviceProperties2)dlsym(lib, "vkGetPhysicalDeviceProperties2");
    vkGetPhysicalDeviceQueueFamilyProperties = (PFN_vkGetPhysicalDeviceQueueFamilyProperties)dlsym(lib, "vkGetPhysicalDeviceQueueFamilyProperties");
    vkGetPhysicalDeviceQueueFamilyProperties2 = (PFN_vkGetPhysicalDeviceQueueFamilyProperties2)dlsym(lib, "vkGetPhysicalDeviceQueueFamilyProperties2");
    vkGetPhysicalDeviceSparseImageFormatProperties = (PFN_vkGetPhysicalDeviceSparseImageFormatProperties)dlsym(lib, "vkGetPhysicalDeviceSparseImageFormatProperties");
    vkGetPhysicalDeviceSparseImageFormatProperties2 = (PFN_vkGetPhysicalDeviceSparseImageFormatProperties2)dlsym(lib, "vkGetPhysicalDeviceSparseImageFormatProperties2");
    vkGetPhysicalDeviceSurfaceCapabilitiesKHR = (PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR)dlsym(lib, "vkGetPhysicalDeviceSurfaceCapabilitiesKHR");
    vkGetPhysicalDeviceSurfaceFormatsKHR = (PFN_vkGetPhysicalDeviceSurfaceFormatsKHR)dlsym(lib, "vkGetPhysicalDeviceSurfaceFormatsKHR");
    vkGetPhysicalDeviceSurfacePresentModesKHR = (PFN_vkGetPhysicalDeviceSurfacePresentModesKHR)dlsym(lib, "vkGetPhysicalDeviceSurfacePresentModesKHR");
    vkGetPhysicalDeviceSurfaceSupportKHR = (PFN_vkGetPhysicalDeviceSurfaceSupportKHR)dlsym(lib, "vkGetPhysicalDeviceSurfaceSupportKHR");
    vkGetPipelineCacheData = (PFN_vkGetPipelineCacheData)dlsym(lib, "vkGetPipelineCacheData");
    vkGetSwapchainImagesKHR = (PFN_vkGetSwapchainImagesKHR)dlsym(lib, "vkGetSwapchainImagesKHR");
    vkInvalidateMappedMemoryRanges = (PFN_vkInvalidateMappedMemoryRanges)dlsym(lib, "vkInvalidateMappedMemoryRanges");
    vkMapMemory = (PFN_vkMapMemory)dlsym(lib, "vkMapMemory");
    vkQueuePresentKHR = (PFN_vkQueuePresentKHR)dlsym(lib, "vkQueuePresentKHR");
    vkQueueSubmit = (PFN_vkQueueSubmit)dlsym(lib, "vkQueueSubmit");
    vkQueueWaitIdle = (PFN_vkQueueWaitIdle)dlsym(lib, "vkQueueWaitIdle");
    vkResetCommandBuffer = (PFN_vkResetCommandBuffer)dlsym(lib, "vkResetCommandBuffer");
    vkResetCommandPool = (PFN_vkResetCommandPool)dlsym(lib, "vkResetCommandPool");
    vkResetDescriptorPool = (PFN_vkResetDescriptorPool)dlsym(lib, "vkResetDescriptorPool");
    vkResetFences = (PFN_vkResetFences)dlsym(lib, "vkResetFences");
    vkUnmapMemory = (PFN_vkUnmapMemory)dlsym(lib, "vkUnmapMemory");
    vkUpdateDescriptorSets = (PFN_vkUpdateDescriptorSets)dlsym(lib, "vkUpdateDescriptorSets");
    vkUpdateDescriptorSetWithTemplate = (PFN_vkUpdateDescriptorSetWithTemplate)dlsym(lib, "vkUpdateDescriptorSetWithTemplate");
    vkWaitForFences = (PFN_vkWaitForFences)dlsym(lib, "vkWaitForFences");

}

static void trim_trailing_slashes(char *s)
{
    size_t n = strlen(s);
    while (n > 1 && s[n - 1] == '/') s[--n] = '\0';
}

static void write_env_line(const char *env, const char *text)
{
    const char *path = getenv(env);
    if (!path || !*path) return;
    FILE *f = fopen(path, "w");
    if (!f) return;
    fprintf(f, "%s\n", text ? text : "");
    fflush(f);
    fclose(f);
}

void hades_vk_write_used(const char *name)
{
    if (vk_custom_user && name && *name) write_env_line("PORTHUB_DRIVER_USED", name);
}

// The state file PortHub's BridgeProvider reads: "error" and "dir" tell it the requested driver fell back.
static void write_status(const char *state, const char *error)
{
    const char *path = getenv("PORTHUB_DRIVER_STATUS");
    if (!path || !*path) return;
    FILE *f = fopen(path, "w");
    if (!f) return;
    fprintf(f, "state=%s\nrequested=%s\ndir=%s\n", state ? state : "", vk_driver_lib, vk_driver_dir);
    if (error && *error) fprintf(f, "error=%s\n", error);
    fflush(f);
    fclose(f);
}

static void *open_system_vulkan(void)
{
    void *lib = dlopen("libvulkan.so", RTLD_NOW);
    if (!lib) lib = dlopen("/system/lib64/libvulkan.so", RTLD_NOW);
    return lib;
}

int hades_vk_selected_loaded(void)
{
    if (!vk_custom_user) return 1;
    char path[PATH_MAX * 2];
    snprintf(path, sizeof path, "%s/%s", vk_driver_dir, vk_driver_lib);
    // La carpeta del driver puede aparecer en /proc/self/maps con otra ruta equivalente
    // (por ejemplo /data/data/... aunque se pidió /data/user/0/...). Aceptar también la
    // carpeta única del driver seguida del nombre de su biblioteca.
    const char *folder = strrchr(vk_driver_dir, '/');
    folder = folder ? folder + 1 : vk_driver_dir;
    char suffix[PATH_MAX + NAME_MAX + 3];
    snprintf(suffix, sizeof suffix, "/%s/%s", folder, vk_driver_lib);
    int use_suffix = folder[0] && strcmp(folder, ".") && strcmp(folder, "..");
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return 0;
    char line[1024];
    int found = 0;
    while (!found && fgets(line, sizeof line, f))
        if (strstr(line, path) || (use_suffix && strstr(line, suffix))) found = 1;
    fclose(f);
    return found;
}

int hades_vk_fallback(const char *error)
{
    fprintf(stderr, "[hades] custom Vulkan driver failed (%s); using Android's driver\n", error ? error : "unknown error");
    void *lib = open_system_vulkan();
    if (lib) {
        vk_lib = lib;
        vk_custom_user = 0;
        load_symbols(lib);
    } else {
        vk_lib = NULL;
        vk_custom_user = 0;
    }
    write_status("fallback", error ? error : "custom driver failed");
    return lib != NULL;
}

void hades_vk_ensure(void)
{
    if (vk_lib) return;
    vk_custom_user = 0;
    const char *dir = getenv("PORTHUB_DRIVER_DIR");
    const char *lib = getenv("PORTHUB_DRIVER_LIB");
    if (dir && *dir && lib && *lib) {
        snprintf(vk_driver_dir, sizeof vk_driver_dir, "%s", dir);
        trim_trailing_slashes(vk_driver_dir);
        snprintf(vk_driver_lib, sizeof vk_driver_lib, "%s", lib);
        char dir_slash[PATH_MAX + 2];
        snprintf(dir_slash, sizeof dir_slash, "%s/", vk_driver_dir);
        const char *hooks = getenv("PORTHUB_DRIVER_HOOKS");
        char self_hooks[PATH_MAX];
        if (!hooks || !*hooks) {
            hooks = NULL;
            Dl_info info;
            if (dladdr((void *)hades_vk_ensure, &info) && info.dli_fname) {
                snprintf(self_hooks, sizeof self_hooks, "%s", info.dli_fname);
                char *slash = strrchr(self_hooks, '/');
                if (slash) {
                    *slash = 0;
                    hooks = self_hooks;
                }
            }
        }
        fprintf(stderr, "[hades] custom Vulkan driver: %s/%s (hooks: %s)\n", vk_driver_dir, vk_driver_lib, hooks ? hooks : "(none)");
        if (!hooks || !*hooks) {
            write_status("fallback", "no hooks directory for the custom Vulkan driver");
        } else {
            void *h = adrenotools_open_libvulkan(RTLD_NOW, ADRENOTOOLS_DRIVER_CUSTOM, NULL, hooks,
                                                 dir_slash, vk_driver_lib, NULL, NULL);
            if (h) {
                vk_lib = h;
                vk_custom_user = 1;
                load_symbols(h);
                return;
            }
            fprintf(stderr, "[hades] could not open custom Vulkan driver %s/%s\n", vk_driver_dir, vk_driver_lib);
            write_status("fallback", "could not open custom Vulkan driver");
        }
    }
    void *system = open_system_vulkan();
    if (!system) {
        fprintf(stderr, "[hades] cannot open Vulkan loader: %s\n", dlerror());
        return;
    }
    vk_lib = system;
    vk_custom_user = 0;
    load_symbols(system);
}
