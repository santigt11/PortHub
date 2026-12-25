// Resolve only signatures supported by the integer/pointer Box64 bridge.
// The guest loader also queries optional commands, which must remain NULL
// when the driver doesn't expose them.
#include "shim.h"
#include "wsi.h"
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#include <stdlib.h>
#include <sys/system_properties.h>

static pthread_mutex_t frame_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t frame_ready = PTHREAD_COND_INITIALIZER;
static int paused;
static void save_cache(void);
void render_pause(int pause)
{
    pthread_mutex_lock(&frame_lock);
    paused = pause;
    if (!pause) pthread_cond_signal(&frame_ready);
    pthread_mutex_unlock(&frame_lock);
    if (pause) {
        // Pause is the safe moment to persist caches: guest main thread blocks in acquire.
        void SerializeAllMapping(void);
        save_cache();
        SerializeAllMapping();
        fprintf(stderr, "[kd] caches serialized on pause\n");
    }
}

static double kd_now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000.0 + ts.tv_nsec / 1e6;
}

// Box64: write any new JIT blocks to the DynaCache folder (normally done at shutdown).
void SerializeAllMapping(void);

static unsigned long long kd_draw_calls, kd_submit_calls, kd_pipeline_calls, kd_pipeline_count;
static double kd_pipeline_ms, kd_acquire_ms;

// The engine keeps its fences, command pools and framebuffers in tables of
// three and indexes them with the number vkAcquireNextImageKHR returns. Some
// drivers (Samsung's Xclipse) make more images than that. The engine then gets
// three images of our own, and present() copies them to the driver's.
enum { GUEST_IMAGES = 3, MAX_IMAGES = 16 };
static struct {
    VkPhysicalDevice gpu;
    VkSwapchainKHR swap;
    VkExtent2D size;
    unsigned real_count, next;
    VkImage real[MAX_IMAGES], image[GUEST_IMAGES];
    VkDeviceMemory memory[GUEST_IMAGES];
    u32 real_index[GUEST_IMAGES];
    // One of each per driver image.
    VkCommandPool pool;
    VkCommandBuffer commands[MAX_IMAGES];
    VkSemaphore copied[MAX_IMAGES];
    VkFence done[MAX_IMAGES];
} chain;

// "adb shell setprop debug.porthub.hades.images 4" and "...hades.bc7 0" imitate
// a driver that makes more images or can't read BC7 textures.
static int imitate(const char *name, int otherwise)
{
    char text[PROP_VALUE_MAX];
    return __system_property_get(name, text) > 0 ? atoi(text) : otherwise;
}
static void format_properties(VkPhysicalDevice gpu, VkFormat format, VkFormatProperties *out)
{
    vkGetPhysicalDeviceFormatProperties(gpu, format, out);
    if ((format == VK_FORMAT_BC7_UNORM_BLOCK || format == VK_FORMAT_BC7_SRGB_BLOCK) &&
        !imitate("debug.porthub.hades.bc7", 1)) memset(out, 0, sizeof *out);
}

static void missing(void *emu, void *data)
{
    (void)emu;
    fprintf(stderr, "[hades] renderer needs %s\n", (char *)data);
    _Exit(14);
}
static void *resolve(const char *name);
static void *native_bridge(const char *name, void *fn);
static void *instance_proc(VkInstance instance, const char *name);
static void *device_proc(VkDevice device, const char *name);

static struct { char *name; bx_import_t im; void *bridge; } native_cmds[1024];
static int nnative;
static pthread_mutex_t native_lock = PTHREAD_MUTEX_INITIALIZER;
static void *native_bridge(const char *name, void *fn)
{
    if (!name || !fn) return NULL;
    pthread_mutex_lock(&native_lock);
    for (int i = 0; i < nnative; ++i)
        if (!strcmp(native_cmds[i].name, name)) {
            void *b = native_cmds[i].bridge;
            pthread_mutex_unlock(&native_lock);
            return b;
        }
    if (nnative >= (int)(sizeof native_cmds / sizeof native_cmds[0])) {
        pthread_mutex_unlock(&native_lock);
        return NULL;
    }
    int i = nnative++;
    native_cmds[i].name = strdup(name);
    native_cmds[i].im.dll = "vulkan-1.dll";
    native_cmds[i].im.name = native_cmds[i].name;
    native_cmds[i].im.fn = fn;
    native_cmds[i].im.calls = 0;
    native_cmds[i].bridge = bx_import_bridge(&native_cmds[i].im);
    void *b = native_cmds[i].bridge;
    pthread_mutex_unlock(&native_lock);
    return b;
}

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
    if (d == warm_device) {
        save_cache();
        vkDestroyPipelineCache(d, warm_cache, NULL);
        warm_device = VK_NULL_HANDLE;
        warm_cache = VK_NULL_HANDLE;
    }
    vkDestroyDevice(d, NULL);
}

// Samsung's Xclipse Vulkan driver omits BC texture compression even though the
// hardware supports it. DXVK makes that feature mandatory, while GameMaker's
// uncompressed texture pages don't use BC formats. Report BC on feature query
// and strip it from the vkCreateDevice feature set so the real driver accepts.
static int kd_real_bc = -1;
static void kd_fake_features(VkPhysicalDeviceFeatures *f)
{
    if (!f) return;
    if (!f->textureCompressionBC) {
        kd_real_bc = 0;
        f->textureCompressionBC = VK_TRUE;
    } else kd_real_bc = 1;
}
static void kd_get_features(VkPhysicalDevice gpu, VkPhysicalDeviceFeatures *f)
{
    vkGetPhysicalDeviceFeatures(gpu, f);
    kd_fake_features(f);
}
static void kd_get_features2(VkPhysicalDevice gpu, VkPhysicalDeviceFeatures2 *f2)
{
    vkGetPhysicalDeviceFeatures2(gpu, f2);
    kd_fake_features(&f2->features);
}

static VkResult create_device(VkPhysicalDevice gpu, const VkDeviceCreateInfo *info,
                              const VkAllocationCallbacks *guest, VkDevice *out)
{
    (void)guest;
    // Clear only the feature we faked; mutate the app's feature structs (the
    // usual stack/heap objects) before handing the chain to the driver.
    VkDeviceCreateInfo local = *info;
    VkPhysicalDeviceFeatures feats;
    if (info->pEnabledFeatures) {
        feats = *info->pEnabledFeatures;
        if (kd_real_bc == 0) feats.textureCompressionBC = VK_FALSE;
        local.pEnabledFeatures = &feats;
    }
    for (const VkBaseInStructure *p = info->pNext; p; p = p->pNext) {
        if (p->sType == VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2 && kd_real_bc == 0) {
            VkPhysicalDeviceFeatures2 *f2 = (VkPhysicalDeviceFeatures2 *)p;
            f2->features.textureCompressionBC = VK_FALSE;
        }
    }
    VkPhysicalDeviceProperties props;
    vkGetPhysicalDeviceProperties(gpu, &props);
    VkResult r = vkCreateDevice(gpu, &local, NULL, out);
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
    static int force_store = -1;
    if (force_store < 0) {
        const char *v = getenv("KD_FORCE_STORE");
        force_store = v ? atoi(v) : 1;
        fprintf(stderr, "[kd] render pass store override: %s\n", force_store ? "on" : "off");
    }
    VkRenderPassCreateInfo copy = *ci;
    VkAttachmentDescription desc[16];
    if (ci->attachmentCount > 16) return VK_ERROR_TOO_MANY_OBJECTS;
    for (u32 i = 0; i < ci->attachmentCount; ++i) {
        desc[i] = ci->pAttachments[i];
        if (desc[i].format == VK_FORMAT_B8G8R8A8_UNORM) desc[i].format = VK_FORMAT_R8G8B8A8_UNORM;
        if (force_store && desc[i].format < VK_FORMAT_D16_UNORM)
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
static struct { VkQueue queue; VkDevice device; u32 family; } queues[8];
static void get_queue(VkDevice d, u32 family, u32 index, VkQueue *out)
{
    vkGetDeviceQueue(d, family, index, out);
    for (unsigned i = 0; i < 8; ++i)
        if (!queues[i].queue || queues[i].queue == *out) {
            queues[i].queue = *out;
            queues[i].device = d;
            queues[i].family = family;
            return;
        }
}
static unsigned find_queue(VkQueue q)
{
    for (unsigned i = 0; i < 8; ++i) if (queues[i].queue == q) return i;
    return 0;
}
static u32 queue_family(VkQueue q) { return queues[find_queue(q)].family; }
static void drop_chain(VkDevice d)
{
    if (!chain.swap) return;
    vkDeviceWaitIdle(d);
    for (unsigned i = 0; i < GUEST_IMAGES; ++i) {
        vkDestroyImage(d, chain.image[i], NULL);
        vkFreeMemory(d, chain.memory[i], NULL);
    }
    for (unsigned i = 0; i < chain.real_count; ++i) {
        vkDestroySemaphore(d, chain.copied[i], NULL);
        vkDestroyFence(d, chain.done[i], NULL);
    }
    vkDestroyCommandPool(d, chain.pool, NULL);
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
static VkPresentModeKHR kd_choose_present_mode(VkSurfaceKHR surface, VkPresentModeKHR requested)
{
    // Keep FIFO unless explicitly asked to test another mode through kd_config.txt.
    VkPresentModeKHR chosen = VK_PRESENT_MODE_FIFO_KHR;
    const char *env = getenv("KD_PRESENT_MODE");
    if (env && *env) {
        if (!strcasecmp(env, "mailbox")) chosen = VK_PRESENT_MODE_MAILBOX_KHR;
        else if (!strcasecmp(env, "immediate")) chosen = VK_PRESENT_MODE_IMMEDIATE_KHR;
        else if (!strcasecmp(env, "requested")) chosen = requested;
    }
    uint32_t n = 0, supported = 0;
    VkPresentModeKHR modes[16];
    if (!vkGetPhysicalDeviceSurfacePresentModesKHR(chain.gpu, surface, &n, NULL) && n) {
        if (n > 16) n = 16;
        if (!vkGetPhysicalDeviceSurfacePresentModesKHR(chain.gpu, surface, &n, modes))
            for (uint32_t i = 0; i < n; ++i) if (modes[i] == chosen) supported = 1;
    }
    if (!supported) chosen = VK_PRESENT_MODE_FIFO_KHR;
    fprintf(stderr, "[kd] present mode requested %d, env '%s', chosen %d (supported %u)\n",
            (int)requested, env ? env : "", (int)chosen, n);
    return chosen;
}
static VkResult make_swap(VkDevice d, const VkSwapchainCreateInfoKHR *ci, const void *a, VkSwapchainKHR *out)
{
    (void)a;
    static int direct = -1;
    if (direct < 0) {
        const char *v = getenv("KD_DIRECT_SWAP");
        direct = v ? atoi(v) : 1;
        fprintf(stderr, "[hades] swap mode: %s\n", direct ? "direct" : "shadow-copy");
    }
    VkSwapchainCreateInfoKHR local = *ci;
    local.imageFormat = VK_FORMAT_R8G8B8A8_UNORM;
    local.presentMode = kd_choose_present_mode(ci->surface, ci->presentMode);
    local.minImageCount = imitate("debug.porthub.hades.images", ci->minImageCount);
    fprintf(stderr, "[hades] swap format %u, transform %u alpha %u\n", ci->imageFormat, ci->preTransform, ci->compositeAlpha);
    local.compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
    VkSurfaceCapabilitiesKHR caps;
    int copies = !vkGetPhysicalDeviceSurfaceCapabilitiesKHR(chain.gpu, ci->surface, &caps) &&
        caps.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    if (copies && !direct) local.imageUsage |= VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    VkResult r = vkCreateSwapchainKHR(d, &local, NULL, out);
    u32 count = 0;
    if (!r) vkGetSwapchainImagesKHR(d, *out, &count, NULL);
    fprintf(stderr, "[hades] swapchain %ux%u result %d, asked for %u images, got %u\n",
            ci->imageExtent.width, ci->imageExtent.height, r, local.minImageCount, count);
    if (r || count <= GUEST_IMAGES) return r;
    if (direct) {
        fprintf(stderr, "[hades] direct play: engine renders on %u real screen images\n", count);
        return r;
    }
    drop_chain(d);
    r = copies && count <= MAX_IMAGES ? make_chain(d, *out, &local, count) : VK_ERROR_INITIALIZATION_FAILED;
    fprintf(stderr, "[hades] copying %u game images to %u screen images: %d\n", GUEST_IMAGES, count, r);
    if (r) {
        drop_chain(d);
        vkDestroySwapchainKHR(d, *out, NULL);
        *out = VK_NULL_HANDLE;
    }
    return r;
}
// Copies the engine's image to the driver's, after the work the engine told
// the presentation to wait for. Returns the semaphore to wait for instead.
static VkResult copy_frame(VkDevice d, VkQueue q, const VkPresentInfoKHR *info, unsigned mine, u32 real)
{
    VkResult r;
    if (!chain.pool) {
        VkCommandPoolCreateInfo pi = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
            .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, .queueFamilyIndex = queue_family(q)};
        if ((r = vkCreateCommandPool(d, &pi, NULL, &chain.pool))) return r;
        VkCommandBufferAllocateInfo ai = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
            .commandPool = chain.pool, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = chain.real_count};
        if ((r = vkAllocateCommandBuffers(d, &ai, chain.commands))) return r;
    }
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
    // DXVK creates SRGB views on a UNORM swapchain image so GPU writes get
    // gamma-encoded. Keep the requested format or the image looks washed out.
    for (unsigned i=0; i<back_count; ++i)
        if (ci->image == back[i])
            fprintf(stderr,"[hades] backbuffer view %u format %d\n",i,ci->format);
    return vkCreateImageView(d, ci, NULL, out);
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
    double t0 = kd_now_ms();
    VkResult r = vkCreateGraphicsPipelines(d, cache, n, infos, NULL, out);
    kd_pipeline_ms += kd_now_ms() - t0;
    __atomic_add_fetch(&kd_pipeline_calls, 1, __ATOMIC_RELAXED);
    __atomic_add_fetch(&kd_pipeline_count, n, __ATOMIC_RELAXED);
    return r;
}
static VkResult queue_submit(VkQueue q, u32 submitCount, const VkSubmitInfo *submits, VkFence fence)
{
    __atomic_add_fetch(&kd_submit_calls, submitCount, __ATOMIC_RELAXED);
    return vkQueueSubmit(q, submitCount, submits, fence);
}
// A landscape SurfaceView on a portrait-native display can remain
// suboptimal for its entire lifetime. Its images are still presentable.
static VkResult acquire(VkDevice d, VkSwapchainKHR swap, u64 delay,
                        VkSemaphore semaphore, VkFence fence, u32 *index)
{
    double t0 = kd_now_ms();
    pthread_mutex_lock(&frame_lock);
    while (paused) pthread_cond_wait(&frame_ready, &frame_lock);
    pthread_mutex_unlock(&frame_lock);
    VkResult r = vkAcquireNextImageKHR(d, swap, delay, semaphore, fence, index);
    kd_acquire_ms += kd_now_ms() - t0;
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
    __atomic_add_fetch(&kd_draw_calls, 1, __ATOMIC_RELAXED);
    vkCmdDrawIndexed(c, n, instances, first, offset, first_instance);
}
static void draw_plain(VkCommandBuffer c, u32 vertexCount, u32 instanceCount,
                       u32 firstVertex, u32 firstInstance)
{
    __atomic_add_fetch(&draws, 1, __ATOMIC_RELAXED);
    __atomic_add_fetch(&kd_draw_calls, 1, __ATOMIC_RELAXED);
    vkCmdDraw(c, vertexCount, instanceCount, firstVertex, firstInstance);
}
void input_frame(void);
static VkResult present(VkQueue q, const VkPresentInfoKHR *info)
{
    static unsigned frames;
    static struct timespec start;
    static unsigned long long seen_draws, seen_submits, seen_pipeline_calls, seen_pipeline_count;
    static double seen_pipeline_ms, seen_acquire_ms;
    double present_t0 = kd_now_ms();
    double acquire_ms = kd_acquire_ms - seen_acquire_ms;
    unsigned long long draw_calls = __atomic_load_n(&kd_draw_calls, __ATOMIC_RELAXED) - seen_draws;
    unsigned long long submit_calls = __atomic_load_n(&kd_submit_calls, __ATOMIC_RELAXED) - seen_submits;
    unsigned long long pipeline_calls = __atomic_load_n(&kd_pipeline_calls, __ATOMIC_RELAXED) - seen_pipeline_calls;
    unsigned long long pipeline_count = __atomic_load_n(&kd_pipeline_count, __ATOMIC_RELAXED) - seen_pipeline_count;
    double pipeline_ms = kd_pipeline_ms - seen_pipeline_ms;
    VkResult r;
    if (chain.swap && info->swapchainCount == 1 && info->pSwapchains[0] == chain.swap) {
        unsigned mine = info->pImageIndices[0];
        u32 real = chain.real_index[mine];
        VkPresentInfoKHR local = *info;
        local.waitSemaphoreCount = 1;
        local.pWaitSemaphores = &chain.copied[real];
        local.pImageIndices = &real;
        r = copy_frame(queues[find_queue(q)].device, q, info, mine, real);
        if (r == VK_SUCCESS) r = vkQueuePresentKHR(q, &local);
    } else r = vkQueuePresentKHR(q, info);
    double present_ms = kd_now_ms() - present_t0;
    double total_ms = present_ms;
    static double last_present_end;
    if (last_present_end) total_ms += present_t0 - last_present_end;
    if (total_ms >= 25.0)
        fprintf(stderr, "[kd] slow frame %u: total %.1fms presentcall %.1fms acquire %.1fms draws +%llu submits +%llu pipelines +%llu/%llu (%.1fms) result %d\n",
                frames + 1, total_ms, present_ms, acquire_ms, draw_calls, submit_calls,
                pipeline_calls, pipeline_count, pipeline_ms, (int)r);
    last_present_end = kd_now_ms();
    seen_draws = __atomic_load_n(&kd_draw_calls, __ATOMIC_RELAXED);
    seen_submits = __atomic_load_n(&kd_submit_calls, __ATOMIC_RELAXED);
    seen_pipeline_calls = __atomic_load_n(&kd_pipeline_calls, __ATOMIC_RELAXED);
    seen_pipeline_count = __atomic_load_n(&kd_pipeline_count, __ATOMIC_RELAXED);
    seen_pipeline_ms = kd_pipeline_ms;
    seen_acquire_ms = kd_acquire_ms;
    input_frame();
    // Persist after startup and periodically so later scene pipelines survive next start.
    // (JIT DynaCache is serialized on pause instead: doing it here cost ~0.9s hitches.)
    if (frames == 300 || frames == 1800 || (frames > 1800 && frames % 3600 == 0)) save_cache();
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
    return r == VK_SUBOPTIMAL_KHR ? VK_SUCCESS : r;
}
static void drop_pipeline(VkDevice d, VkPipeline p, const void *a)
{ (void)a; vkDestroyPipeline(d, p, NULL); }
static void drop_swap(VkDevice d, VkSwapchainKHR s, const void *a)
{
    (void)a;
    if (s == chain.swap) drop_chain(d);
    vkDestroySwapchainKHR(d, s, NULL);
}

#define ENTRY(n, f) {{"vulkan-1.dll", #n, (void *)(f), 0}, NULL}
#define DIRECT(n) ENTRY(n, n)
static struct { bx_import_t im; void *bridge; } commands[] = {
    ENTRY(vkCreateDebugReportCallbackEXT, create_report),
    ENTRY(vkEnumerateInstanceExtensionProperties, hades_extensions),
    ENTRY(vkGetPhysicalDeviceFeatures2KHR, kd_get_features2),
    ENTRY(vkGetPhysicalDeviceFeatures2, kd_get_features2),
    ENTRY(vkGetPhysicalDeviceProperties2KHR, vkGetPhysicalDeviceProperties2),
    ENTRY(vkGetPhysicalDeviceMemoryProperties2KHR, vkGetPhysicalDeviceMemoryProperties2),
    ENTRY(vkGetPhysicalDeviceFormatProperties2KHR, vkGetPhysicalDeviceFormatProperties2),
    ENTRY(vkGetPhysicalDeviceQueueFamilyProperties2KHR, vkGetPhysicalDeviceQueueFamilyProperties2),
    ENTRY(vkCreateInstance, create_instance),
    ENTRY(vkGetInstanceProcAddr, instance_proc),
    ENTRY(vkGetDeviceProcAddr, device_proc),
    DIRECT(vkEnumerateInstanceVersion),
    DIRECT(vkEnumerateInstanceLayerProperties),
    DIRECT(vkEnumeratePhysicalDevices),
    DIRECT(vkEnumerateDeviceExtensionProperties),
    DIRECT(vkEnumerateDeviceLayerProperties),
    ENTRY(vkGetPhysicalDeviceFeatures, kd_get_features),
    DIRECT(vkGetPhysicalDeviceProperties),
    ENTRY(vkGetPhysicalDeviceFormatProperties, format_properties),
    DIRECT(vkGetPhysicalDeviceImageFormatProperties),
    DIRECT(vkGetPhysicalDeviceMemoryProperties),
    DIRECT(vkGetPhysicalDeviceQueueFamilyProperties),
    DIRECT(vkGetPhysicalDeviceSparseImageFormatProperties),
    DIRECT(vkEnumeratePhysicalDeviceGroups),
    DIRECT(vkGetPhysicalDeviceProperties2),
    DIRECT(vkGetPhysicalDeviceFormatProperties2),
    DIRECT(vkGetPhysicalDeviceImageFormatProperties2),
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
    ENTRY(vkGetDeviceQueue, get_queue), DIRECT(vkDeviceWaitIdle), DIRECT(vkQueueWaitIdle), ENTRY(vkQueueSubmit, queue_submit),
    DIRECT(vkAllocateCommandBuffers), DIRECT(vkFreeCommandBuffers), DIRECT(vkResetCommandPool),
    DIRECT(vkBeginCommandBuffer), DIRECT(vkEndCommandBuffer), DIRECT(vkResetCommandBuffer),
    ENTRY(vkCreateDescriptorUpdateTemplateKHR, make_DescriptorUpdateTemplate),
    ENTRY(vkDestroyDescriptorUpdateTemplateKHR, drop_DescriptorUpdateTemplate),
    ENTRY(vkUpdateDescriptorSetWithTemplateKHR, vkUpdateDescriptorSetWithTemplate),
    DIRECT(vkUpdateDescriptorSetWithTemplate),
    DIRECT(vkAllocateDescriptorSets), DIRECT(vkUpdateDescriptorSets), DIRECT(vkFreeDescriptorSets),
    DIRECT(vkResetDescriptorPool), DIRECT(vkGetFenceStatus), DIRECT(vkWaitForFences), DIRECT(vkResetFences),
    DIRECT(vkGetBufferMemoryRequirements), DIRECT(vkGetImageMemoryRequirements),
    DIRECT(vkGetBufferMemoryRequirements2), DIRECT(vkGetImageMemoryRequirements2),
    ENTRY(vkGetBufferMemoryRequirements2KHR, vkGetBufferMemoryRequirements2),
    ENTRY(vkGetImageMemoryRequirements2KHR, vkGetImageMemoryRequirements2),
    DIRECT(vkBindBufferMemory), DIRECT(vkBindImageMemory), DIRECT(vkMapMemory), DIRECT(vkUnmapMemory),
    DIRECT(vkFlushMappedMemoryRanges), DIRECT(vkInvalidateMappedMemoryRanges),
    DIRECT(vkCmdPipelineBarrier), DIRECT(vkCmdClearColorImage), DIRECT(vkCmdClearDepthStencilImage),
    DIRECT(vkCmdCopyBuffer), DIRECT(vkCmdCopyBufferToImage), DIRECT(vkCmdCopyImageToBuffer),
    DIRECT(vkCmdCopyImage), DIRECT(vkCmdBlitImage), DIRECT(vkCmdFillBuffer), DIRECT(vkCmdUpdateBuffer),
    DIRECT(vkCmdBeginRenderPass), DIRECT(vkCmdEndRenderPass), DIRECT(vkCmdBindPipeline),
    DIRECT(vkCmdBindDescriptorSets), DIRECT(vkCmdSetViewport), DIRECT(vkCmdSetScissor),
    DIRECT(vkCmdBindVertexBuffers), DIRECT(vkCmdBindIndexBuffer), DIRECT(vkCmdPushConstants),
    ENTRY(vkCmdDraw, draw_plain), ENTRY(vkCmdDrawIndexed, draw), DIRECT(vkCmdDispatch),
};

static void *instance_proc(VkInstance instance, const char *name)
{
    if (!name) return NULL;
    void *wsi = hades_wsi_proc(name);
    if (wsi && strcmp(name, "vkCreateInstance")) return wsi;
    PFN_vkVoidFunction fn = vkGetInstanceProcAddr(instance, name);
    if (!fn) return NULL;
    void *r = resolve(name);
    return r ? r : native_bridge(name, (void *)fn);
}

static void *resolve(const char *name)
{
    static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
    for (size_t i = 0; i < sizeof commands / sizeof commands[0]; ++i) {
        if (strcmp(commands[i].im.name, name)) continue;
        pthread_mutex_lock(&lock);
        if (!commands[i].bridge) commands[i].bridge = bx_import_bridge(&commands[i].im);
        void *p = commands[i].bridge;
        pthread_mutex_unlock(&lock);
        return p;
    }
    return NULL;
}

static void *device_proc(VkDevice device, const char *name)
{
    if (!name) return NULL;
    PFN_vkVoidFunction fn = vkGetDeviceProcAddr(device, name);
    if (!fn) return NULL;
    void *r = resolve(name);
    return r ? r : native_bridge(name, (void *)fn);
}

void *hades_loader_proc(const char *name)
{
    return instance_proc(VK_NULL_HANDLE, name);
}
