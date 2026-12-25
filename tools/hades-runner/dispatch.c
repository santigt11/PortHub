// Resolve only signatures supported by the integer/pointer Box64 bridge.
// The guest loader also queries optional commands, which must remain NULL
// when the driver doesn't expose them.
#include "shim.h"
#include "wsi.h"
#include <unistd.h>
#include <pthread.h>
#include <stdlib.h>
#include <time.h>
#include <sys/system_properties.h>

int hades_fps_choice_now(void);
int hades_fps_limit_now(void);
void hades_fps_persist(int choice);

static pthread_mutex_t frame_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t frame_ready = PTHREAD_COND_INITIALIZER;
static int paused;
void render_pause(int pause)
{
    pthread_mutex_lock(&frame_lock);
    paused = pause;
    if (!pause) pthread_cond_signal(&frame_ready);
    pthread_mutex_unlock(&frame_lock);
}

// The engine keeps its fences, command pools and framebuffers in tables of
// three and indexes them with the number vkAcquireNextImageKHR returns. Some
// drivers (Samsung's Xclipse) make more images than that. The engine then gets
// three images of our own, and present() copies them to the driver's.
enum { GUEST_IMAGES = 3, MAX_IMAGES = 16, MAX_QUEUES = 16 };
static struct {
    VkPhysicalDevice gpu;
    VkDevice device;
    VkSwapchainKHR swap;
    VkExtent2D size;
    unsigned real_count, next;
    VkImage real[MAX_IMAGES], image[GUEST_IMAGES];
    VkDeviceMemory memory[GUEST_IMAGES];
    u32 real_index[GUEST_IMAGES];
    // One of each per driver image.
    VkCommandPool pool;
    u32 family;
    VkCommandBuffer commands[MAX_IMAGES];
    VkSemaphore copied[MAX_IMAGES];
    VkFence done[MAX_IMAGES];
} chain;

typedef struct { VkQueue queue; VkDevice device; u32 family; } QueueRef;
static QueueRef queues[MAX_QUEUES];
static void drop_chain(void);
static void clear_queues(VkDevice d)
{
    for (unsigned i = 0; i < MAX_QUEUES; ++i)
        if (queues[i].device == d) { memset(&queues[i], 0, sizeof queues[i]); }
}

// "adb shell setprop debug.porthub.hades.images 4" and "...hades.bc7 0" imitate
// a driver that makes more images or can't read BC7 textures.
static int imitate(const char *name, int otherwise)
{
    char text[PROP_VALUE_MAX];
    return __system_property_get(name, text) > 0 ? atoi(text) : otherwise;
}
static int hides_bc7(VkFormat format)
{
    if (format != VK_FORMAT_BC7_UNORM_BLOCK && format != VK_FORMAT_BC7_SRGB_BLOCK) return 0;
    char text[PROP_VALUE_MAX];
    if (__system_property_get("debug.porthub.hades.bc7", text) > 0) return atoi(text) == 0;
    // Hades instalado con paquetes BC3 (porthub.properties bc3=on, exportado por DriverStart):
    // un driver puede anunciar BC7 y el motor buscaría Packages/720p, que no están descargados.
    const char *bc3 = getenv("PORTHUB_HADES_BC3");
    return bc3 && bc3[0] && bc3[0] != '0';
}
static void format_properties(VkPhysicalDevice gpu, VkFormat format, VkFormatProperties *out)
{
    vkGetPhysicalDeviceFormatProperties(gpu, format, out);
    if (hides_bc7(format)) memset(out, 0, sizeof *out);
}
static void format_properties2(VkPhysicalDevice gpu, VkFormat format, VkFormatProperties2 *out)
{
    vkGetPhysicalDeviceFormatProperties2(gpu, format, out);
    if (out && hides_bc7(format)) memset(&out->formatProperties, 0, sizeof out->formatProperties);
}
static VkResult image_format_properties(VkPhysicalDevice gpu, VkFormat format, VkImageType type,
    VkImageTiling tiling, VkImageUsageFlags usage, VkImageCreateFlags flags, VkImageFormatProperties *out)
{
    if (hides_bc7(format)) return VK_ERROR_FORMAT_NOT_SUPPORTED;
    return vkGetPhysicalDeviceImageFormatProperties(gpu, format, type, tiling, usage, flags, out);
}
static VkResult image_format_properties2(VkPhysicalDevice gpu, const VkPhysicalDeviceImageFormatInfo2 *info,
    VkImageFormatProperties2 *out)
{
    if (info && hides_bc7(info->format)) return VK_ERROR_FORMAT_NOT_SUPPORTED;
    return vkGetPhysicalDeviceImageFormatProperties2(gpu, info, out);
}

static void missing(void *emu, void *data)
{
    (void)emu;
    fprintf(stderr, "[hades] renderer needs %s\n", (char *)data);
    _Exit(14);
}
static void *resolve(const char *name);
static void *instance_proc(VkInstance instance, const char *name);
static void *device_proc(VkDevice device, const char *name);

// Hades supplies no cache during shader warmup. Keep one in the private
// Android files directory and discard it on GPU or driver changes.
static VkPipelineCache warm_cache;
static VkDevice warm_device;
static char cache_path[96];
enum { CACHE_LIMIT = 64 << 20 };
static void open_cache(VkDevice device, const VkPhysicalDeviceProperties *gpu)
{
    snprintf(cache_path, sizeof cache_path, "pipelines-%x-%x-%x.bin",
             gpu->vendorID, gpu->deviceID, gpu->driverVersion);
    VkPipelineCacheCreateInfo ci = { .sType = VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO };
    FILE *file = fopen(cache_path, "rb");
    void *data = NULL;
    if (file) {
        long size = fseek(file, 0, SEEK_END) ? -1 : ftell(file);
        rewind(file);
        if (size >= 32 && size <= CACHE_LIMIT && (data = malloc(size)) &&
            fread(data, 1, size, file) == (size_t)size &&
            !memcmp((char *)data + 16, gpu->pipelineCacheUUID, VK_UUID_SIZE)) {
            ci.initialDataSize = size;
            ci.pInitialData = data;
        }
        fclose(file);
    }
    if (vkCreatePipelineCache(device, &ci, NULL, &warm_cache) == VK_SUCCESS) {
        warm_device = device;
        fprintf(stderr, "[hades] reused %zu pipeline bytes\n", ci.initialDataSize);
    } else warm_cache = VK_NULL_HANDLE;
    free(data);
}
static void save_cache(void)
{
    size_t n = 0;
    if (!warm_cache || vkGetPipelineCacheData(warm_device, warm_cache, &n, NULL) ||
        n <= 32 || n > CACHE_LIMIT) return;
    void *data = malloc(n);
    if (!data) return;
    if (vkGetPipelineCacheData(warm_device, warm_cache, &n, data) == VK_SUCCESS) {
        FILE *f = fopen("pipelines.tmp", "wb");
        if (f) {
            int ok = fwrite(data, 1, n, f) == n;
            if (!fclose(f) && ok) rename("pipelines.tmp", cache_path);
            else unlink("pipelines.tmp");
        }
    }
    free(data);
}
static void drop_device(VkDevice d, const void *guest)
{
    (void)guest;
    if (chain.device == d) drop_chain();
    clear_queues(d);
    if (d == warm_device) {
        vkDestroyPipelineCache(d, warm_cache, NULL);
        warm_device = VK_NULL_HANDLE;
        warm_cache = VK_NULL_HANDLE;
    }
    vkDestroyDevice(d, NULL);
}

static VkResult create_device(VkPhysicalDevice gpu, const VkDeviceCreateInfo *info,
                              const VkAllocationCallbacks *guest, VkDevice *out)
{
    (void)guest;
    VkPhysicalDeviceProperties props;
    vkGetPhysicalDeviceProperties(gpu, &props);
    VkResult r = vkCreateDevice(gpu, info, NULL, out);
    chain.gpu = gpu;
    if (r == VK_SUCCESS && !warm_device) open_cache(*out, &props);
    fprintf(stderr, "[hades] engine vkCreateDevice on %s returned %d\n", props.deviceName, r);
    return r;
}

static VkResult create_instance(const VkInstanceCreateInfo *in, const VkAllocationCallbacks *a, VkInstance *out)
{
    VkInstanceCreateInfo info = *in;
    for (const VkBaseInStructure *p = info.pNext; p; p = p->pNext) {
        fprintf(stderr, "[hades] instance chain %u\n", p->sType);
        if (p->sType != VK_STRUCTURE_TYPE_VALIDATION_FEATURES_EXT &&
            p->sType != VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT &&
            p->sType != VK_STRUCTURE_TYPE_DEBUG_REPORT_CALLBACK_CREATE_INFO_EXT) break;
        info.pNext = p->pNext;
    }
    VkResult result = hades_instance(&info, a, out);
    fprintf(stderr, "[hades] engine vkCreateInstance returned %d\n", result);
    if (result != VK_SUCCESS) _Exit(13);
    return result;
}

static VkBool32 report(VkDebugReportFlagsEXT flags, VkDebugReportObjectTypeEXT type,
                       uint64_t object, size_t location, int32_t code,
                       const char *layer, const char *message, void *user)
{
    (void)flags; (void)type; (void)object; (void)location; (void)code; (void)user;
    fprintf(stderr, "[vulkan] %s: %s\n", layer, message);
    return VK_FALSE;
}
static VkResult create_report(VkInstance instance, const VkDebugReportCallbackCreateInfoEXT *in,
                              const VkAllocationCallbacks *guest, VkDebugReportCallbackEXT *out)
{
    (void)guest;
    PFN_vkCreateDebugReportCallbackEXT fn = (PFN_vkCreateDebugReportCallbackEXT)
        vkGetInstanceProcAddr(instance, "vkCreateDebugReportCallbackEXT");
    VkDebugReportCallbackCreateInfoEXT info = {
        .sType = VK_STRUCTURE_TYPE_DEBUG_REPORT_CALLBACK_CREATE_INFO_EXT,
        .flags = in->flags, .pfnCallback = report
    };
    return fn ? fn(instance, &info, NULL, out) : VK_ERROR_EXTENSION_NOT_PRESENT;
}

// Allocation callbacks contain guest code. Always use matching native
// allocation and destruction, even when the game supplies a custom allocator.
#define OBJECTS(X) X(Buffer) X(BufferView) X(CommandPool) X(DescriptorPool) \
    X(DescriptorSetLayout) X(DescriptorUpdateTemplate) X(Event) X(Fence) X(Framebuffer) X(Image) \
    X(PipelineCache) X(PipelineLayout) X(QueryPool) X(Sampler) \
    X(Semaphore) X(ShaderModule)
#define OBJECT(type) \
static VkResult make_##type(VkDevice d, const Vk##type##CreateInfo *ci, const void *a, Vk##type *out) \
{ (void)a; return vkCreate##type(d, ci, NULL, out); } \
static void drop_##type(VkDevice d, Vk##type obj, const void *a) \
{ (void)a; vkDestroy##type(d, obj, NULL); }
OBJECTS(OBJECT)
// Desktop renderers may rely on color attachments surviving the end of
// the pass. Tile GPUs discard them when the store operation is DONT_CARE.
static VkResult make_pass(VkDevice d, const VkRenderPassCreateInfo *ci, const void *a, VkRenderPass *out)
{
    (void)a;
    VkRenderPassCreateInfo copy = *ci;
    VkAttachmentDescription desc[16];
    if (ci->attachmentCount > 16) return VK_ERROR_TOO_MANY_OBJECTS;
    for (u32 i = 0; i < ci->attachmentCount; ++i) {
        desc[i] = ci->pAttachments[i];
        if (desc[i].format == VK_FORMAT_B8G8R8A8_UNORM) desc[i].format = VK_FORMAT_R8G8B8A8_UNORM;
        if (desc[i].format < VK_FORMAT_D16_UNORM)
            desc[i].storeOp = VK_ATTACHMENT_STORE_OP_STORE;
    }
    copy.pAttachments = desc;
    return vkCreateRenderPass(d, &copy, NULL, out);
}
static void drop_pass(VkDevice d, VkRenderPass pass, const void *a)
{ (void)a; vkDestroyRenderPass(d, pass, NULL); }
static VkResult allocate(VkDevice d, const VkMemoryAllocateInfo *i, const void *a, VkDeviceMemory *m)
{ (void)a; return vkAllocateMemory(d, i, NULL, m); }
static void deallocate(VkDevice d, VkDeviceMemory m, const void *a)
{ (void)a; vkFreeMemory(d, m, NULL); }
static void register_queue(VkDevice d, u32 family, VkQueue q)
{
    if (!q) return;
    for (unsigned i = 0; i < MAX_QUEUES; ++i)
        if (queues[i].queue == q) {
            if (queues[i].device == d) queues[i].family = family;
            return;
        }
    for (unsigned i = 0; i < MAX_QUEUES; ++i)
        if (!queues[i].queue) {
            queues[i].queue = q;
            queues[i].device = d;
            queues[i].family = family;
            return;
        }
    fprintf(stderr, "[hades] device queue table full, queue left unregistered\n");
}
static void get_queue(VkDevice d, u32 family, u32 index, VkQueue *out)
{
    vkGetDeviceQueue(d, family, index, out);
    if (out) register_queue(d, family, *out);
}
static void get_queue2(VkDevice d, const VkDeviceQueueInfo2 *info, VkQueue *out)
{
    vkGetDeviceQueue2(d, info, out);
    if (out) register_queue(d, info ? info->queueFamilyIndex : 0, *out);
}
static QueueRef *find_queue(VkQueue q)
{
    for (unsigned i = 0; i < MAX_QUEUES; ++i) if (queues[i].queue == q) return &queues[i];
    return NULL;
}
static void drop_chain(void)
{
    VkDevice d = chain.device;
    if (d) {
        vkDeviceWaitIdle(d);
        for (unsigned i = 0; i < GUEST_IMAGES; ++i) {
            if (chain.image[i]) vkDestroyImage(d, chain.image[i], NULL);
            if (chain.memory[i]) vkFreeMemory(d, chain.memory[i], NULL);
        }
        for (unsigned i = 0; i < chain.real_count; ++i) {
            if (chain.copied[i]) vkDestroySemaphore(d, chain.copied[i], NULL);
            if (chain.done[i]) vkDestroyFence(d, chain.done[i], NULL);
        }
        if (chain.pool) vkDestroyCommandPool(d, chain.pool, NULL);
    }
    VkPhysicalDevice gpu = chain.gpu;
    memset(&chain, 0, sizeof chain);
    chain.gpu = gpu;
}
static int memory_type(u32 allowed)
{
    VkPhysicalDeviceMemoryProperties m;
    vkGetPhysicalDeviceMemoryProperties(chain.gpu, &m);
    for (u32 i = 0; i < m.memoryTypeCount; ++i)
        if (allowed & (1u << i) && m.memoryTypes[i].propertyFlags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) return i;
    return -1;
}
static VkResult make_chain(VkDevice d, VkSwapchainKHR swap, const VkSwapchainCreateInfoKHR *ci, unsigned count)
{
    chain.device = d;
    chain.swap = swap;
    chain.size = ci->imageExtent;
    u32 n = MAX_IMAGES;
    VkResult r = vkGetSwapchainImagesKHR(d, swap, &n, chain.real);
    if (r || n != count) return VK_ERROR_INITIALIZATION_FAILED;
    chain.real_count = n;
    for (unsigned i = 0; i < GUEST_IMAGES; ++i) {
        VkImageCreateInfo info = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .imageType = VK_IMAGE_TYPE_2D, .format = ci->imageFormat,
            .extent = {ci->imageExtent.width, ci->imageExtent.height, 1}, .mipLevels = 1, .arrayLayers = 1,
            .samples = VK_SAMPLE_COUNT_1_BIT, .tiling = VK_IMAGE_TILING_OPTIMAL,
            .usage = ci->imageUsage | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
        };
        if ((r = vkCreateImage(d, &info, NULL, &chain.image[i]))) return r;
        VkMemoryRequirements need;
        vkGetImageMemoryRequirements(d, chain.image[i], &need);
        int type = memory_type(need.memoryTypeBits);
        if (type < 0) return VK_ERROR_OUT_OF_DEVICE_MEMORY;
        VkMemoryAllocateInfo mem = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
            .allocationSize = need.size, .memoryTypeIndex = type};
        if ((r = vkAllocateMemory(d, &mem, NULL, &chain.memory[i])) ||
            (r = vkBindImageMemory(d, chain.image[i], chain.memory[i], 0))) return r;
    }
    for (unsigned i = 0; i < n; ++i) {
        VkSemaphoreCreateInfo si = {.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        VkFenceCreateInfo fi = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO, .flags = VK_FENCE_CREATE_SIGNALED_BIT};
        if ((r = vkCreateSemaphore(d, &si, NULL, &chain.copied[i])) ||
            (r = vkCreateFence(d, &fi, NULL, &chain.done[i]))) return r;
    }
    return VK_SUCCESS;
}
static VkResult make_swap(VkDevice d, const VkSwapchainCreateInfoKHR *ci, const void *a, VkSwapchainKHR *out)
{
    (void)a;
    VkSwapchainCreateInfoKHR local = *ci;
    local.imageFormat = VK_FORMAT_R8G8B8A8_UNORM;
    local.presentMode = VK_PRESENT_MODE_FIFO_KHR;
    local.minImageCount = imitate("debug.porthub.hades.images", ci->minImageCount);
    fprintf(stderr, "[hades] swap format %u, transform %u alpha %u\n", ci->imageFormat, ci->preTransform, ci->compositeAlpha);
    local.compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
    VkSurfaceCapabilitiesKHR caps;
    int copies = !vkGetPhysicalDeviceSurfaceCapabilitiesKHR(chain.gpu, ci->surface, &caps) &&
        caps.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    if (copies) local.imageUsage |= VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    VkResult r = vkCreateSwapchainKHR(d, &local, NULL, out);
    u32 count = 0;
    VkResult counted = r;
    if (!r) counted = vkGetSwapchainImagesKHR(d, *out, &count, NULL);
    fprintf(stderr, "[hades] swapchain %ux%u result %d, asked for %u images, got %u\n",
            ci->imageExtent.width, ci->imageExtent.height, r, local.minImageCount, count);
    if (r) return r;
    if (counted != VK_SUCCESS) {
        vkDestroySwapchainKHR(d, *out, NULL);
        *out = VK_NULL_HANDLE;
        return counted;
    }
    if (count <= GUEST_IMAGES) {
        drop_chain();
        return VK_SUCCESS;
    }
    drop_chain();
    r = copies && count <= MAX_IMAGES ? make_chain(d, *out, &local, count) : VK_ERROR_INITIALIZATION_FAILED;
    fprintf(stderr, "[hades] copying %u game images to %u screen images: %d\n", GUEST_IMAGES, count, r);
    if (r) {
        drop_chain();
        vkDestroySwapchainKHR(d, *out, NULL);
        *out = VK_NULL_HANDLE;
    }
    return r;
}
// Copies the engine's image to the driver's, after the work the engine told
// the presentation to wait for. Returns the semaphore to wait for instead.
static VkResult copy_frame(VkDevice d, u32 family, VkQueue q, const VkPresentInfoKHR *info, unsigned mine, u32 real)
{
    VkResult r;
    if (d != chain.device || !chain.swap || real >= chain.real_count || mine >= GUEST_IMAGES) return VK_ERROR_DEVICE_LOST;
    if (!chain.pool) {
        chain.family = family;
        VkCommandPoolCreateInfo pi = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
            .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, .queueFamilyIndex = family};
        if ((r = vkCreateCommandPool(d, &pi, NULL, &chain.pool))) return r;
        VkCommandBufferAllocateInfo ai = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
            .commandPool = chain.pool, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = chain.real_count};
        if ((r = vkAllocateCommandBuffers(d, &ai, chain.commands))) return r;
    } else if (chain.family != family) return VK_ERROR_DEVICE_LOST;
    if ((r = vkWaitForFences(d, 1, &chain.done[real], VK_TRUE, UINT64_MAX)) ||
        (r = vkResetFences(d, 1, &chain.done[real]))) return r;
    VkCommandBuffer c = chain.commands[real];
    VkCommandBufferBeginInfo bi = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
        .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
    if ((r = vkBeginCommandBuffer(c, &bi))) return r;
    VkImageSubresourceRange all = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    VkImageMemoryBarrier before[2] = {{
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT, .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
        .oldLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .image = chain.image[mine], .subresourceRange = all
    }, {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
        .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .image = chain.real[real], .subresourceRange = all
    }};
    vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 2, before);
    VkImageSubresourceLayers layer = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    VkImageCopy region = {.srcSubresource = layer, .dstSubresource = layer, .extent = {chain.size.width, chain.size.height, 1}};
    vkCmdCopyImage(c, chain.image[mine], VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                   chain.real[real], VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
    // Back to the layout the engine left its image in. This also holds its
    // next frame in the same image until the copy has been made.
    VkImageMemoryBarrier after[2] = {before[0], before[1]};
    after[0].srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
    after[0].dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
    after[0].oldLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    after[0].newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    after[1].srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    after[1].dstAccessMask = 0;
    after[1].oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    after[1].newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, NULL, 0, NULL, 2, after);
    if ((r = vkEndCommandBuffer(c))) return r;
    VkPipelineStageFlags stages[8];
    if (info->waitSemaphoreCount > 8) return VK_ERROR_TOO_MANY_OBJECTS;
    for (u32 i = 0; i < info->waitSemaphoreCount; ++i) stages[i] = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
    VkSubmitInfo si = {.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
        .waitSemaphoreCount = info->waitSemaphoreCount, .pWaitSemaphores = info->pWaitSemaphores, .pWaitDstStageMask = stages,
        .commandBufferCount = 1, .pCommandBuffers = &c, .signalSemaphoreCount = 1, .pSignalSemaphores = &chain.copied[real]};
    return vkQueueSubmit(q, 1, &si, chain.done[real]);
}
static VkImage back[16];
static unsigned back_count;
static VkResult make_view(VkDevice d, const VkImageViewCreateInfo *ci, const void *a, VkImageView *out)
{
    (void)a;
    VkImageViewCreateInfo copy = *ci;
    for (unsigned i=0; i<back_count; ++i)
        if (ci->image == back[i]) {
            fprintf(stderr,"[hades] backbuffer view %u format %d\n",i,ci->format);
            copy.format = VK_FORMAT_R8G8B8A8_UNORM;
        }
    return vkCreateImageView(d, &copy, NULL, out);
}
static void drop_view(VkDevice d, VkImageView v, const void *a)
{ (void)a; vkDestroyImageView(d,v,NULL); }
static VkResult swap_images(VkDevice d, VkSwapchainKHR swap, u32 *count, VkImage *images)
{
    uint32_t requested = images ? *count : 0;
    VkResult result = VK_SUCCESS;
    if (swap == chain.swap && chain.swap) {
        if (images && *count < GUEST_IMAGES) result = VK_INCOMPLETE;
        else *count = GUEST_IMAGES;
        if (images) memcpy(images, chain.image, *count * sizeof *images);
    } else result = vkGetSwapchainImagesKHR(d, swap, count, images);
    if (images && *count <= 16) {
        back_count = *count;
        memcpy(back, images, back_count * sizeof *back);
    }
    fprintf(stderr, "[hades] swap images request %u, got %u, result %d\n", requested, *count, result);
    return result;
}
static VkResult pipelines(VkDevice d, VkPipelineCache cache, u32 n,
                          const VkGraphicsPipelineCreateInfo *infos, const void *a, VkPipeline *out)
{
    (void)a;
    if (!cache && d == warm_device) cache = warm_cache;
    return vkCreateGraphicsPipelines(d, cache, n, infos, NULL, out);
}
// A landscape SurfaceView on a portrait-native display can remain
// suboptimal for its entire lifetime. Its images are still presentable.
static VkResult acquire(VkDevice d, VkSwapchainKHR swap, u64 delay,
                        VkSemaphore semaphore, VkFence fence, u32 *index)
{
    pthread_mutex_lock(&frame_lock);
    while (paused) pthread_cond_wait(&frame_ready, &frame_lock);
    pthread_mutex_unlock(&frame_lock);
    VkResult r = vkAcquireNextImageKHR(d, swap, delay, semaphore, fence, index);
    if (swap == chain.swap && chain.swap && (r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR)) {
        unsigned mine = chain.next;
        chain.next = (mine + 1) % GUEST_IMAGES;
        chain.real_index[mine] = *index;
        *index = mine;
    }
    return r == VK_SUBOPTIMAL_KHR ? VK_SUCCESS : r;
}
static unsigned draws;
static void draw(VkCommandBuffer c, u32 n, u32 instances, u32 first, int offset, u32 first_instance)
{
    __atomic_add_fetch(&draws, 1, __ATOMIC_RELAXED);
    vkCmdDrawIndexed(c, n, instances, first, offset, first_instance);
}
void input_frame(void);
static VkResult present(VkQueue q, const VkPresentInfoKHR *info)
{
    static unsigned frames;
    static struct timespec start;
    VkResult r;
    if (chain.swap && info->swapchainCount == 1 && info->pSwapchains[0] == chain.swap) {
        unsigned mine = info->pImageIndices[0];
        u32 real = mine < GUEST_IMAGES ? chain.real_index[mine] : 0;
        VkPresentInfoKHR local = *info;
        local.waitSemaphoreCount = 1;
        local.pWaitSemaphores = &chain.copied[real];
        local.pImageIndices = &real;
        QueueRef *entry = find_queue(q);
        if (!entry || entry->device != chain.device || mine >= GUEST_IMAGES) {
            fprintf(stderr, "[hades] present on an unregistered queue or image\n");
            r = VK_ERROR_DEVICE_LOST;
        } else {
            r = copy_frame(entry->device, entry->family, q, info, mine, real);
            if (r == VK_SUCCESS) r = vkQueuePresentKHR(q, &local);
        }
    } else r = vkQueuePresentKHR(q, info);
    input_frame();
    if (frames == 0) save_cache();
    if (frames % 300 == 0) {
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        double seconds = (now.tv_sec - start.tv_sec) + (now.tv_nsec - start.tv_nsec) / 1e9;
        if (frames && seconds > 0) fprintf(stderr, "[hades] 300 frames at %.1f fps\n", 300 / seconds);
        start = now;
    }
    if (++frames <= 3 || !(frames % 300))
        fprintf(stderr, "[hades] presentation %u returned %d, %u indexed draws\n", frames, r,
                __atomic_load_n(&draws, __ATOMIC_RELAXED));
    static int saved_choice = -1;
    int choice = hades_fps_choice_now();
    if (saved_choice < 0) saved_choice = choice;
    else if (choice != saved_choice) {
        saved_choice = choice;
        hades_fps_persist(choice);
    }
    int limit = hades_fps_limit_now();
    static struct timespec next;
    if (limit > 0) {
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        if (!next.tv_sec && !next.tv_nsec) next = now;
        if (now.tv_sec < next.tv_sec || (now.tv_sec == next.tv_sec && now.tv_nsec < next.tv_nsec)) {
            clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &next, NULL);
            clock_gettime(CLOCK_MONOTONIC, &now);
        }
        long long period = 1000000000LL / limit;
        next.tv_nsec += (long)(period % 1000000000LL);
        next.tv_sec += (time_t)(period / 1000000000LL) + next.tv_nsec / 1000000000L;
        next.tv_nsec %= 1000000000L;
        if (next.tv_sec < now.tv_sec || (next.tv_sec == now.tv_sec && next.tv_nsec <= now.tv_nsec)) {
            next = now;
            next.tv_nsec += (long)(period % 1000000000LL);
            next.tv_sec += (time_t)(period / 1000000000LL) + next.tv_nsec / 1000000000L;
            next.tv_nsec %= 1000000000L;
        }
    } else {
        next.tv_sec = next.tv_nsec = 0;
    }
    return r == VK_SUBOPTIMAL_KHR ? VK_SUCCESS : r;
}
static void drop_pipeline(VkDevice d, VkPipeline p, const void *a)
{ (void)a; vkDestroyPipeline(d, p, NULL); }
static void drop_swap(VkDevice d, VkSwapchainKHR s, const void *a)
{
    (void)a;
    if (s == chain.swap) drop_chain();
    vkDestroySwapchainKHR(d, s, NULL);
}

#define ENTRY(n, f) {{"vulkan-1.dll", #n, (void *)(f), 0}, NULL}
#define DIRECT(n) ENTRY(n, NULL)
static struct { bx_import_t im; void *bridge; } commands[] = {
    ENTRY(vkCreateDebugReportCallbackEXT, create_report),
    ENTRY(vkGetPhysicalDeviceFeatures2KHR, NULL),
    ENTRY(vkGetPhysicalDeviceProperties2KHR, NULL),
    ENTRY(vkGetPhysicalDeviceMemoryProperties2KHR, NULL),
    ENTRY(vkGetPhysicalDeviceFormatProperties2KHR, format_properties2),
    ENTRY(vkGetPhysicalDeviceQueueFamilyProperties2KHR, NULL),
    ENTRY(vkCreateInstance, create_instance),
    ENTRY(vkGetInstanceProcAddr, instance_proc),
    ENTRY(vkGetDeviceProcAddr, device_proc),
    DIRECT(vkEnumerateInstanceVersion),
    DIRECT(vkEnumerateInstanceLayerProperties),
    DIRECT(vkEnumeratePhysicalDevices),
    DIRECT(vkEnumerateDeviceExtensionProperties),
    DIRECT(vkEnumerateDeviceLayerProperties),
    DIRECT(vkGetPhysicalDeviceFeatures),
    DIRECT(vkGetPhysicalDeviceProperties),
    ENTRY(vkGetPhysicalDeviceFormatProperties, format_properties),
    ENTRY(vkGetPhysicalDeviceImageFormatProperties, image_format_properties),
    DIRECT(vkGetPhysicalDeviceMemoryProperties),
    DIRECT(vkGetPhysicalDeviceQueueFamilyProperties),
    DIRECT(vkGetPhysicalDeviceSparseImageFormatProperties),
    DIRECT(vkEnumeratePhysicalDeviceGroups),
    DIRECT(vkGetPhysicalDeviceFeatures2),
    DIRECT(vkGetPhysicalDeviceProperties2),
    ENTRY(vkGetPhysicalDeviceFormatProperties2, format_properties2),
    ENTRY(vkGetPhysicalDeviceImageFormatProperties2, image_format_properties2),
    ENTRY(vkGetPhysicalDeviceImageFormatProperties2KHR, image_format_properties2),
    DIRECT(vkGetPhysicalDeviceMemoryProperties2),
    DIRECT(vkGetPhysicalDeviceQueueFamilyProperties2),
    DIRECT(vkGetPhysicalDeviceSparseImageFormatProperties2),
    ENTRY(vkCreateDevice, create_device),
    ENTRY(vkDestroyDevice, drop_device),
#define PAIR(type) ENTRY(vkCreate##type, make_##type), ENTRY(vkDestroy##type, drop_##type),
    OBJECTS(PAIR)
    ENTRY(vkCreateImageView, make_view), ENTRY(vkDestroyImageView, drop_view),
    ENTRY(vkCreateRenderPass, make_pass), ENTRY(vkDestroyRenderPass, drop_pass),
    ENTRY(vkCreateGraphicsPipelines, pipelines), ENTRY(vkDestroyPipeline, drop_pipeline),
    ENTRY(vkAllocateMemory, allocate), ENTRY(vkFreeMemory, deallocate),
    ENTRY(vkCreateSwapchainKHR, make_swap), ENTRY(vkDestroySwapchainKHR, drop_swap),
    ENTRY(vkGetSwapchainImagesKHR, swap_images), ENTRY(vkAcquireNextImageKHR, acquire), ENTRY(vkQueuePresentKHR, present),
    ENTRY(vkGetDeviceQueue, get_queue), ENTRY(vkGetDeviceQueue2, get_queue2),
    DIRECT(vkDeviceWaitIdle), DIRECT(vkQueueWaitIdle), DIRECT(vkQueueSubmit),
    DIRECT(vkAllocateCommandBuffers), DIRECT(vkFreeCommandBuffers), DIRECT(vkResetCommandPool),
    DIRECT(vkBeginCommandBuffer), DIRECT(vkEndCommandBuffer), DIRECT(vkResetCommandBuffer),
    ENTRY(vkCreateDescriptorUpdateTemplateKHR, make_DescriptorUpdateTemplate),
    ENTRY(vkDestroyDescriptorUpdateTemplateKHR, drop_DescriptorUpdateTemplate),
    ENTRY(vkUpdateDescriptorSetWithTemplateKHR, NULL),
    DIRECT(vkUpdateDescriptorSetWithTemplate),
    DIRECT(vkAllocateDescriptorSets), DIRECT(vkUpdateDescriptorSets), DIRECT(vkFreeDescriptorSets),
    DIRECT(vkResetDescriptorPool), DIRECT(vkGetFenceStatus), DIRECT(vkWaitForFences), DIRECT(vkResetFences),
    DIRECT(vkGetBufferMemoryRequirements), DIRECT(vkGetImageMemoryRequirements),
    DIRECT(vkGetBufferMemoryRequirements2), DIRECT(vkGetImageMemoryRequirements2),
    ENTRY(vkGetBufferMemoryRequirements2KHR, NULL),
    ENTRY(vkGetImageMemoryRequirements2KHR, NULL),
    DIRECT(vkBindBufferMemory), DIRECT(vkBindImageMemory), DIRECT(vkMapMemory), DIRECT(vkUnmapMemory),
    DIRECT(vkFlushMappedMemoryRanges), DIRECT(vkInvalidateMappedMemoryRanges),
    DIRECT(vkCmdPipelineBarrier), DIRECT(vkCmdClearColorImage), DIRECT(vkCmdClearDepthStencilImage),
    DIRECT(vkCmdCopyBuffer), DIRECT(vkCmdCopyBufferToImage), DIRECT(vkCmdCopyImageToBuffer),
    DIRECT(vkCmdCopyImage), DIRECT(vkCmdBlitImage), DIRECT(vkCmdFillBuffer), DIRECT(vkCmdUpdateBuffer),
    DIRECT(vkCmdBeginRenderPass), DIRECT(vkCmdEndRenderPass), DIRECT(vkCmdBindPipeline),
    DIRECT(vkCmdBindDescriptorSets), DIRECT(vkCmdSetViewport), DIRECT(vkCmdSetScissor),
    DIRECT(vkCmdBindVertexBuffers), DIRECT(vkCmdBindIndexBuffer), DIRECT(vkCmdPushConstants),
    DIRECT(vkCmdDraw), ENTRY(vkCmdDrawIndexed, draw), DIRECT(vkCmdDispatch),
};

static void *instance_proc(VkInstance instance, const char *name)
{
    if (!name) return NULL;
    void *wsi = hades_wsi_proc(name);
    if (wsi && strcmp(name, "vkCreateInstance")) return wsi;
    if (!vkGetInstanceProcAddr(instance, name)) return NULL;
    return resolve(name);
}

static void *resolve(const char *name)
{
    static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
    for (size_t i = 0; i < sizeof commands / sizeof commands[0]; ++i) {
        if (strcmp(commands[i].im.name, name)) continue;
        pthread_mutex_lock(&lock);
        if (!commands[i].im.fn) commands[i].im.fn = hades_vk_lookup(name);
        if (!commands[i].im.fn) {
            pthread_mutex_unlock(&lock);
            fprintf(stderr, "[hades] Vulkan command unavailable: %s\n", name);
            return NULL;
        }
        if (!commands[i].bridge) commands[i].bridge = bx_import_bridge(&commands[i].im);
        void *p = commands[i].bridge;
        pthread_mutex_unlock(&lock);
        return p;
    }
    char *label = strdup(name);
    return bx_bridge_cb(missing, label, label);
}

static void *device_proc(VkDevice device, const char *name)
{
    return name && vkGetDeviceProcAddr(device, name) ? resolve(name) : NULL;
}

void *hades_loader_proc(const char *name)
{
    return instance_proc(VK_NULL_HANDLE, name);
}
