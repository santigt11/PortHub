// Resolve only signatures supported by the integer/pointer Box64 bridge.
// The guest loader also queries optional commands, which must remain NULL
// when the driver doesn't expose them.
#define _GNU_SOURCE
#include "shim.h"
#include "wsi.h"
#include <unistd.h>
#include <pthread.h>
#include <time.h>
#include <stdlib.h>
#include <sys/system_properties.h>
#include <android/log.h>
#include <dirent.h>
#include <string.h>
#include <sched.h>

#define CACHE_LOG(...) __android_log_print(ANDROID_LOG_INFO, "hades_cache", __VA_ARGS__)
#define FRAME_LOG(...) __android_log_print(ANDROID_LOG_INFO, "hades_frame", __VA_ARGS__)
#define DIAG_LOG(...) __android_log_print(ANDROID_LOG_INFO, "hades_diag", __VA_ARGS__)
// Box64: escribe en disco las traducciones JIT de los módulos guest (dynacache.c).
extern void SerializeAllMapping(void);
static long long mono_ns(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (long long)t.tv_sec * 1000000000LL + t.tv_nsec;
}
static long long last_acquire_ns, last_copy_fence_ns, last_copy_submit_ns;
static unsigned long long pipelines_call_ns;

// Diagnóstico detallado (solo medicion, sin efecto funcional): se activa con
// "adb shell setprop debug.porthub.hades.diag 1" y vuelca cada SUMMARY un resumen
// hades_diag con contadores de llamadas Vulkan costosas y foto de hilos/proceso.
static int diag_enabled(void)
{
    static int on = -1;
    if (on < 0) {
        char v[PROP_VALUE_MAX];
        on = __system_property_get("debug.porthub.hades.diag", v) > 0 && v[0] == '1';
    }
    return on;
}
static unsigned long long d_submit_n, d_submit_ns, d_fence_n, d_fence_ns;
static unsigned long long d_pipe_n, d_pipe_ns, d_create_n, d_create_ns, d_image_n, d_image_ns;
static unsigned long long d_copyimg_n, d_copyimg_ns;
// Histograma de tiempos de frame del intervalo (solo diagnóstico, en ms): <=16.7, <=20, <=25, <=33.3, <=50, <=100, >100.
static unsigned long long diag_hist[7], diag_dt_sum, diag_gap_sum, diag_acq_sum, diag_frame_n;

int hades_fps_choice_now(void);
int hades_fps_limit_now(void);
void hades_fps_persist(int choice);
void display_set_frame_rate(int fps);

static pthread_mutex_t frame_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t frame_ready = PTHREAD_COND_INITIALIZER;
static int paused;
static int save_requested, save_complete, pause_save_requested;
static void flush_caches(void);
void render_pause(int pause)
{
    pthread_mutex_lock(&frame_lock);
    paused = pause;
    // Al pausar (Home, menú rápido) solo se guardan los pipelines (~11 ms medidos): serializar el
    // DynaCache entero aquí bloqueaba la reanudación ~300 ms. El guardado completo queda para la salida.
    if (pause) pause_save_requested = 1;
    pthread_cond_broadcast(&frame_ready);
    pthread_mutex_unlock(&frame_lock);
}

// Llamada desde Java antes de cerrar el proceso: pide al hilo del motor que guarde
// cachés y espera (como máximo 5 s) a que termine.
void hades_save_caches_now(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    ts.tv_sec += 5;
    pthread_mutex_lock(&frame_lock);
    save_complete = 0;
    save_requested = 1;
    pthread_cond_broadcast(&frame_ready);
    while (!save_complete) {
        if (pthread_cond_timedwait(&frame_ready, &frame_lock, &ts) != 0) break;
    }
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
    // un driver puede anunciar BC7 emulado y el motor buscaría Packages/720p, que no están descargados.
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
static unsigned long long pipelines_made, pipelines_saved;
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
        CACHE_LOG("pipeline cache: reuse %zu bytes from %s", ci.initialDataSize, cache_path);
    } else warm_cache = VK_NULL_HANDLE;
    free(data);
}
static int save_cache(int force)
{
    if (!warm_cache) return 0;
    unsigned long long made = __atomic_load_n(&pipelines_made, __ATOMIC_RELAXED);
    if (!force && made == pipelines_saved) return 0;
    struct timespec t0, t1;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    size_t n = 0;
    if (vkGetPipelineCacheData(warm_device, warm_cache, &n, NULL) ||
        n <= 32 || n > CACHE_LIMIT) return 0;
    void *data = malloc(n);
    if (!data) return 0;
    int saved = 0;
    if (vkGetPipelineCacheData(warm_device, warm_cache, &n, data) == VK_SUCCESS) {
        FILE *f = fopen("pipelines.tmp", "wb");
        if (f) {
            int ok = fwrite(data, 1, n, f) == n;
            if (!fclose(f) && ok) { rename("pipelines.tmp", cache_path); saved = 1; }
            else unlink("pipelines.tmp");
        }
    }
    free(data);
    clock_gettime(CLOCK_MONOTONIC, &t1);
    double ms = (t1.tv_sec - t0.tv_sec) * 1000.0 + (t1.tv_nsec - t0.tv_nsec) / 1e6;
    if (saved) {
        pipelines_saved = made;
        CACHE_LOG("pipeline cache: saved %zu bytes (%llu pipelines) in %.1f ms -> %s", n, made, ms, cache_path);
        fprintf(stderr, "[hades] saved %zu pipeline bytes in %.1f ms\n", n, ms);
    }
    return saved;
}
static void flush_caches(void)
{
    save_cache(0);
    struct timespec t0, t1;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    extern void SerializeAllMapping(void);
    SerializeAllMapping();
    clock_gettime(CLOCK_MONOTONIC, &t1);
    double ms = (t1.tv_sec - t0.tv_sec) * 1000.0 + (t1.tv_nsec - t0.tv_nsec) / 1e6;
    int files = 0;
    long long bytes = 0;
    const char *dir = getenv("BOX64_DYNACACHE_FOLDER");
    extern void hades_dynacache_stats(const char *, int *, long long *);
    if (dir) hades_dynacache_stats(dir, &files, &bytes);
    CACHE_LOG("dynacache: SerializeAllMapping() %.1f ms -> %d archivos, %lld bytes", ms, files, bytes);
    fprintf(stderr, "[hades] dynacache serialized in %.1f ms (%d files, %lld bytes)\n", ms, files, bytes);
}
static void drop_device(VkDevice d, const void *guest)
{
    (void)guest;
    if (chain.device == d) drop_chain();
    clear_queues(d);
    if (d == warm_device) {
        save_cache(1);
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
{ (void)a; \
  if (diag_enabled()) { long long t = mono_ns(); VkResult r = vkCreate##type(d, ci, NULL, out); \
      unsigned long long el = (unsigned long long)(mono_ns() - t); \
      __atomic_add_fetch(&d_create_n, 1, __ATOMIC_RELAXED); \
      __atomic_add_fetch(&d_create_ns, el, __ATOMIC_RELAXED); \
      if (!strcmp(#type, "Image")) { __atomic_add_fetch(&d_image_n, 1, __ATOMIC_RELAXED); __atomic_add_fetch(&d_image_ns, el, __ATOMIC_RELAXED); } \
      return r; } \
  return vkCreate##type(d, ci, NULL, out); } \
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
    // Con 4 imágenes el vkAcquireNextImageKHR de RADV espera ~8,5 ms por frame (tirones); con 6 baja a
    // ~0,1 ms en reposo pero vuelve a ~5 ms con efectos pesados; con 8 se mantiene ~0,1 ms también ahí.
    // El defecto pide al menos 8; la propiedad debug.porthub.hades.images sigue mandando si está puesta.
    local.minImageCount = imitate("debug.porthub.hades.images", ci->minImageCount > 8 ? ci->minImageCount : 8);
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
    FRAME_LOG("swapchain %ux%u asked=%u got=%u copy=%d", ci->imageExtent.width,
              ci->imageExtent.height, local.minImageCount, count, count > GUEST_IMAGES && copies);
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
    long long tf = mono_ns();
    if ((r = vkWaitForFences(d, 1, &chain.done[real], VK_TRUE, UINT64_MAX)) ||
        (r = vkResetFences(d, 1, &chain.done[real]))) return r;
    last_copy_fence_ns = mono_ns() - tf;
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
    long long ts = mono_ns();
    r = vkQueueSubmit(q, 1, &si, chain.done[real]);
    last_copy_submit_ns = mono_ns() - ts;
    if (last_copy_submit_ns > 5000000LL)
        FRAME_LOG("slow copy vkQueueSubmit %.1f ms", last_copy_submit_ns / 1e6);
    return r;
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
    long long t = mono_ns();
    VkResult r = vkCreateGraphicsPipelines(d, cache, n, infos, NULL, out);
    long long elapsed = mono_ns() - t;
    if (diag_enabled()) {
        __atomic_add_fetch(&d_pipe_n, n, __ATOMIC_RELAXED);
        __atomic_add_fetch(&d_pipe_ns, (unsigned long long)elapsed, __ATOMIC_RELAXED);
    }
    if (r == VK_SUCCESS && cache && cache == warm_cache && n) {
        __atomic_add_fetch(&pipelines_made, n, __ATOMIC_RELAXED);
        __atomic_add_fetch(&pipelines_call_ns, (unsigned long long)elapsed, __ATOMIC_RELAXED);
    }
    if (elapsed > 5000000LL)
        FRAME_LOG("slow vkCreateGraphicsPipelines %.1f ms n=%u", elapsed / 1e6, n);
    return r;
}
static VkResult wait_fences(VkDevice d, u32 n, const VkFence *fences, VkBool32 all, u64 timeout)
{
    long long t = mono_ns();
    VkResult r = vkWaitForFences(d, n, fences, all, timeout);
    long long el = mono_ns() - t;
    if (diag_enabled()) {
        __atomic_add_fetch(&d_fence_n, n, __ATOMIC_RELAXED);
        __atomic_add_fetch(&d_fence_ns, (unsigned long long)el, __ATOMIC_RELAXED);
    }
    long long ms = el / 1000000LL;
    if (ms >= 5) FRAME_LOG("slow engine vkWaitForFences %lld ms n=%u timeout=%llu ret=%d",
                           ms, n, (unsigned long long)timeout, r);
    return r;
}
static VkResult queue_submit(VkQueue q, u32 n, const VkSubmitInfo *submits, VkFence fence)
{
    long long t = mono_ns();
    VkResult r = vkQueueSubmit(q, n, submits, fence);
    long long el = mono_ns() - t;
    if (diag_enabled()) {
        __atomic_add_fetch(&d_submit_n, 1, __ATOMIC_RELAXED);
        __atomic_add_fetch(&d_submit_ns, (unsigned long long)el, __ATOMIC_RELAXED);
    }
    long long ms = el / 1000000LL;
    if (ms >= 5) FRAME_LOG("slow engine vkQueueSubmit %lld ms n=%u ret=%d", ms, n, r);
    return r;
}
static VkResult queue_wait_idle(VkQueue q)
{
    long long t = mono_ns();
    VkResult r = vkQueueWaitIdle(q);
    long long ms = (mono_ns() - t) / 1000000LL;
    if (ms >= 5) FRAME_LOG("slow vkQueueWaitIdle %lld ms ret=%d", ms, r);
    return r;
}
static VkResult device_wait_idle(VkDevice d)
{
    long long t = mono_ns();
    VkResult r = vkDeviceWaitIdle(d);
    long long ms = (mono_ns() - t) / 1000000LL;
    if (ms >= 5) FRAME_LOG("slow vkDeviceWaitIdle %lld ms ret=%d", ms, r);
    return r;
}
// A landscape SurfaceView on a portrait-native display can remain
// suboptimal for its entire lifetime. Its images are still presentable.
static VkResult acquire(VkDevice d, VkSwapchainKHR swap, u64 delay,
                        VkSemaphore semaphore, VkFence fence, u32 *index)
{
    pthread_mutex_lock(&frame_lock);
    for (;;) {
        if (save_requested) {
            save_requested = 0;
            pthread_mutex_unlock(&frame_lock);
            flush_caches();
            pthread_mutex_lock(&frame_lock);
            save_complete = 1;
            pthread_cond_broadcast(&frame_ready);
            continue;
        }
        if (pause_save_requested) {
            pause_save_requested = 0;
            pthread_mutex_unlock(&frame_lock);
            save_cache(0);
            pthread_mutex_lock(&frame_lock);
            continue;
        }
        if (paused) {
            pthread_cond_wait(&frame_ready, &frame_lock);
            continue;
        }
        break;
    }
    pthread_mutex_unlock(&frame_lock);
    long long ta = mono_ns();
    VkResult r = vkAcquireNextImageKHR(d, swap, delay, semaphore, fence, index);
    last_acquire_ns = mono_ns() - ta;
    if (last_acquire_ns > 5000000LL)
        FRAME_LOG("slow acquire %.1f ms ret=%d", last_acquire_ns / 1e6, r);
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
// Foto de proceso/hilos para hades_diag: CPU por hilo (ticks), RSS/swap, fallos de pagina e I/O.
void display_peek_take_stats(unsigned long long *calls, unsigned long long *sleeps, unsigned long long *sleep_ns);
void hades_stdio_take_stats(unsigned long long *opens, unsigned long long *freads,
                            unsigned long long *bytes, unsigned long long *read_ns);
struct thread_prev { int tid; unsigned long long ticks; char comm[24]; };
static struct thread_prev prev_threads[96];
static int n_prev_threads;
static unsigned long long prev_majflt, prev_rchar, prev_readb, prev_wchar, prev_writeb;
static void diag_snapshot(void)
{
    unsigned long long submit_n = __atomic_exchange_n(&d_submit_n, 0, __ATOMIC_RELAXED);
    unsigned long long submit_ns = __atomic_exchange_n(&d_submit_ns, 0, __ATOMIC_RELAXED);
    unsigned long long fence_n = __atomic_exchange_n(&d_fence_n, 0, __ATOMIC_RELAXED);
    unsigned long long fence_ns = __atomic_exchange_n(&d_fence_ns, 0, __ATOMIC_RELAXED);
    unsigned long long pipe_n = __atomic_exchange_n(&d_pipe_n, 0, __ATOMIC_RELAXED);
    unsigned long long pipe_ns = __atomic_exchange_n(&d_pipe_ns, 0, __ATOMIC_RELAXED);
    unsigned long long create_n = __atomic_exchange_n(&d_create_n, 0, __ATOMIC_RELAXED);
    unsigned long long create_ns = __atomic_exchange_n(&d_create_ns, 0, __ATOMIC_RELAXED);
    unsigned long long image_n = __atomic_exchange_n(&d_image_n, 0, __ATOMIC_RELAXED);
    unsigned long long image_ns = __atomic_exchange_n(&d_image_ns, 0, __ATOMIC_RELAXED);
    unsigned long long copyimg_n = __atomic_exchange_n(&d_copyimg_n, 0, __ATOMIC_RELAXED);
    unsigned long long copyimg_ns = __atomic_exchange_n(&d_copyimg_ns, 0, __ATOMIC_RELAXED);
    struct thread_prev cur[96]; int ncur = 0;
    unsigned long long majflt = 0;
    char path[128], buf[4096];
    snprintf(path, sizeof path, "/proc/self/stat");
    FILE *f = fopen(path, "r");
    if (f && fgets(buf, sizeof buf, f)) {
        char *rp = strrchr(buf, ')');
        if (rp) {
            char *save = NULL, *tok = strtok_r(rp + 2, " ", &save);
            int idx = 0;
            while (tok && idx < 13) {
                if (idx == 9) majflt = strtoull(tok, NULL, 10);
                tok = strtok_r(NULL, " ", &save);
                idx++;
            }
        }
    }
    if (f) fclose(f);
    snprintf(path, sizeof path, "/proc/self/task");
    DIR *dir = opendir(path);
    if (dir) {
        struct dirent *de;
        while ((de = readdir(dir)) && ncur < 96) {
            if (de->d_name[0] < '0' || de->d_name[0] > '9') continue;
            char p2[160];
            snprintf(p2, sizeof p2, "/proc/self/task/%s/stat", de->d_name);
            FILE *tf = fopen(p2, "r");
            if (!tf) continue;
            char tb[1024];
            unsigned long long ticks = 0;
            if (fgets(tb, sizeof tb, tf)) {
                char *lp = strchr(tb, '('), *rp = strrchr(tb, ')');
                if (lp && rp && rp > lp) {
                    size_t cl = (size_t)(rp - lp - 1);
                    if (cl >= sizeof cur[ncur].comm) cl = sizeof cur[ncur].comm - 1;
                    memcpy(cur[ncur].comm, lp + 1, cl); cur[ncur].comm[cl] = 0;
                    char *save = NULL, *tok = strtok_r(rp + 2, " ", &save);
                    int idx = 0;
                    while (tok && idx < 13) {
                        if (idx == 11 || idx == 12) ticks += strtoull(tok, NULL, 10);
                        tok = strtok_r(NULL, " ", &save);
                        idx++;
                    }
                    cur[ncur].tid = atoi(de->d_name);
                    cur[ncur].ticks = ticks;
                    ncur++;
                }
            }
            fclose(tf);
        }
        closedir(dir);
    }
    long rss_kb = 0, swap_kb = 0;
    f = fopen("/proc/self/status", "r");
    if (f) {
        while (fgets(buf, sizeof buf, f)) {
            long v;
            if (sscanf(buf, "VmRSS: %ld", &v) == 1) rss_kb = v;
            if (sscanf(buf, "VmSwap: %ld", &v) == 1) swap_kb = v;
        }
        fclose(f);
    }
    unsigned long long rchar = 0, readb = 0, wchar = 0, writeb = 0;
    f = fopen("/proc/self/io", "r");
    if (f) {
        unsigned long long v;
        while (fgets(buf, sizeof buf, f)) {
            if (sscanf(buf, "rchar: %llu", &v) == 1) rchar = v;
            else if (sscanf(buf, "read_bytes: %llu", &v) == 1) readb = v;
            else if (sscanf(buf, "wchar: %llu", &v) == 1) wchar = v;
            else if (sscanf(buf, "write_bytes: %llu", &v) == 1) writeb = v;
        }
        fclose(f);
    }
    // Top 4 hilos por CPU (ticks, 100 Hz) desde la foto anterior.
    char top[256] = "";
    for (int slot = 0; slot < 4; slot++) {
        int best = -1; unsigned long long bestd = 0;
        for (int i = 0; i < ncur; i++) {
            unsigned long long prev = 0;
            for (int j = 0; j < n_prev_threads; j++)
                if (prev_threads[j].tid == cur[i].tid) { prev = prev_threads[j].ticks; break; }
            unsigned long long delta = cur[i].ticks >= prev ? cur[i].ticks - prev : 0;
            if (delta > bestd) {
                // evitar repetir el mismo tid ya elegido en slots anteriores
                char needle[32]; snprintf(needle, sizeof needle, " %d(", cur[i].tid);
                if (!strstr(top, needle)) { best = i; bestd = delta; }
            }
        }
        if (best >= 0 && bestd > 0) {
            char piece[64];
            snprintf(piece, sizeof piece, " %d(%s)=%llu", cur[best].tid, cur[best].comm, bestd);
            strncat(top, piece, sizeof top - strlen(top) - 1);
        }
    }
    unsigned long long peek_calls = 0, peek_sleeps = 0, peek_sleep_ns = 0;
    unsigned long long stdio_opens = 0, stdio_freads = 0, stdio_bytes = 0, stdio_read_ns = 0;
    display_peek_take_stats(&peek_calls, &peek_sleeps, &peek_sleep_ns);
    hades_stdio_take_stats(&stdio_opens, &stdio_freads, &stdio_bytes, &stdio_read_ns);
    unsigned long long fn = diag_frame_n;
    DIAG_LOG("DIAG submit=%llu/%.1fms fence=%llu/%.1fms pipe=%llu/%.1fms create=%llu/%.1fms image=%llu/%.1fms copyimg=%llu/%.1fms majflt=%llu rssKB=%ld swapKB=%ld rchar=%llu readB=%llu wchar=%llu writeB=%llu threads:%s frames=%llu avgdt=%.1f avgap=%.1f avgacq=%.1f hist=%llu/%llu/%llu/%llu/%llu/%llu/%llu peek=%llu/%llu/%.1fms open=%llu fread=%llu/%.1fMB/%.1fms",
             submit_n, submit_ns / 1e6, fence_n, fence_ns / 1e6, pipe_n, pipe_ns / 1e6,
             create_n, create_ns / 1e6, image_n, image_ns / 1e6, copyimg_n, copyimg_ns / 1e6,
             majflt >= prev_majflt ? majflt - prev_majflt : 0, rss_kb, swap_kb,
             rchar - prev_rchar, readb - prev_readb, wchar - prev_wchar, writeb - prev_writeb, top,
             fn, fn ? diag_dt_sum / (double)fn / 1e6 : 0, fn ? diag_gap_sum / (double)fn / 1e6 : 0,
             fn ? diag_acq_sum / (double)fn / 1e6 : 0,
             diag_hist[0], diag_hist[1], diag_hist[2], diag_hist[3], diag_hist[4], diag_hist[5], diag_hist[6],
             peek_calls, peek_sleeps, peek_sleep_ns / 1e6,
             stdio_opens, stdio_freads, stdio_bytes / 1048576.0, stdio_read_ns / 1e6);
    diag_dt_sum = diag_gap_sum = diag_acq_sum = diag_frame_n = 0;
    memset(diag_hist, 0, sizeof diag_hist);
    prev_majflt = majflt; prev_rchar = rchar; prev_readb = readb; prev_wchar = wchar; prev_writeb = writeb;
    memcpy(prev_threads, cur, sizeof cur);
    n_prev_threads = ncur;
    // Detalle de memoria cada ~60 s (12 snapshots) solo con debug.porthub.hades.mem=1.
    static int mem_on = -1, mem_ticks;
    if (mem_on < 0) { char v[PROP_VALUE_MAX]; mem_on = __system_property_get("debug.porthub.hades.mem", v) > 0 && v[0] == '1'; }
    if (mem_on && ++mem_ticks % 12 == 0) {
        long mrss = 0, mpss = 0, mswap = 0, manon = 0, mdirty = 0, v;
        FILE *mf = fopen("/proc/self/smaps_rollup", "r");
        if (mf) {
            while (fgets(buf, sizeof buf, mf)) {
                if (sscanf(buf, "Rss: %ld", &v) == 1) mrss = v;
                else if (sscanf(buf, "Pss: %ld", &v) == 1) mpss = v;
                else if (sscanf(buf, "Swap: %ld", &v) == 1) mswap = v;
                else if (sscanf(buf, "Anonymous: %ld", &v) == 1) manon = v;
                else if (sscanf(buf, "Private_Dirty: %ld", &v) == 1) mdirty = v;
            }
            fclose(mf);
        }
        DIAG_LOG("MEM rssKB=%ld pssKB=%ld swapKB=%ld anonKB=%ld dirtyKB=%ld", mrss, mpss, mswap, manon, mdirty);
        // Agregado por tipo de mapping: anónimo (heap/motor+JIT), fichero y ejecutable (JIT).
        long anon_rss = 0, file_rss = 0, exec_rss = 0, nmap = 0, cur_rss = 0;
        int cur_exec = 0, cur_file = 0;
        FILE *sf = fopen("/proc/self/smaps", "r");
        if (sf) {
            while (fgets(buf, sizeof buf, sf)) {
                if (buf[0] >= '0' && buf[0] <= '9' && strchr(buf, 'p')) {
                    // Cabecera "inicio-fin perms … ruta": cerrar el mapping anterior.
                    if (nmap) {
                        if (cur_exec) exec_rss += cur_rss;
                        else if (cur_file) file_rss += cur_rss;
                        else anon_rss += cur_rss;
                    }
                    nmap++; cur_rss = 0;
                    cur_exec = strstr(buf, " rwxp") || strstr(buf, " r-xp") || strstr(buf, " -xp");
                    cur_file = strchr(buf, '/') != NULL;
                } else if (sscanf(buf, "Rss: %ld", &v) == 1) cur_rss = v;
            }
            if (nmap) {
                if (cur_exec) exec_rss += cur_rss;
                else if (cur_file) file_rss += cur_rss;
                else anon_rss += cur_rss;
            }
            fclose(sf);
        }
        DIAG_LOG("SMAPS n=%ld anonKB=%ld fileKB=%ld execKB=%ld", nmap, anon_rss, file_rss, exec_rss);
    }
    // Nota: no hay malloc_trim en bionic, así que no se intenta recortar el heap desde
    // el runner; el detalle SMAPS de arriba sirve para decidir otra palanca si aparece.
}

static void copy_to_image(VkCommandBuffer cmd, VkBuffer src, VkImage dst, VkImageLayout layout,
                          u32 regionCount, const VkBufferImageCopy *regions)
{
    if (diag_enabled()) {
        long long t = mono_ns();
        vkCmdCopyBufferToImage(cmd, src, dst, layout, regionCount, regions);
        __atomic_add_fetch(&d_copyimg_n, regionCount, __ATOMIC_RELAXED);
        __atomic_add_fetch(&d_copyimg_ns, (unsigned long long)(mono_ns() - t), __ATOMIC_RELAXED);
        return;
    }
    vkCmdCopyBufferToImage(cmd, src, dst, layout, regionCount, regions);
}

static VkResult present(VkQueue q, const VkPresentInfoKHR *info)
{
    static unsigned frames;
    static struct timespec start;
    static long long last_entry, last_exit;
    static unsigned slow_logs;
    static unsigned interval_slow;
    static long long interval_max_gap, interval_max_copy, interval_max_present, interval_max_sleep, interval_max_pipe, interval_max_dt;
    long long t_entry = mono_ns();
    long long copy_ns = 0, present_ns = 0, sleep_ns = 0, input_ns = 0;
    last_copy_fence_ns = last_copy_submit_ns = 0;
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
            long long tc = mono_ns();
            r = copy_frame(entry->device, entry->family, q, info, mine, real);
            copy_ns = mono_ns() - tc;
            if (r == VK_SUCCESS) {
                long long tp = mono_ns();
                r = vkQueuePresentKHR(q, &local);
                present_ns = mono_ns() - tp;
            }
        }
    } else {
        long long tp = mono_ns();
        r = vkQueuePresentKHR(q, info);
        present_ns = mono_ns() - tp;
    }
    long long ti = mono_ns();
    input_frame();
    input_ns = mono_ns() - ti;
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
    display_set_frame_rate(limit);
    // Experimento de ritmo (apagado por defecto): debug.porthub.hades.pacer=vsync omite el
    // sueño software y deja el ritmo al FIFO/vsync de Vulkan (con setFrameRate ya pedido).
    static int pacer_vsync = -1;
    if (pacer_vsync < 0) { char v[PROP_VALUE_MAX]; pacer_vsync = __system_property_get("debug.porthub.hades.pacer", v) > 0 && !strcmp(v, "vsync"); }
    static struct timespec next;
    if (limit > 0) {
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        if (!next.tv_sec && !next.tv_nsec) next = now;
        if (!pacer_vsync && (now.tv_sec < next.tv_sec || (now.tv_sec == next.tv_sec && now.tv_nsec < next.tv_nsec))) {
            long long ts = mono_ns();
            clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &next, NULL);
            sleep_ns = mono_ns() - ts;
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
    // Diagnóstico: desglose de frames lentos (>24 ms de intervalo o fase >5 ms).
    long long t_exit = mono_ns();
    long long gap_ns = last_exit ? t_entry - last_exit : 0;
    long long dt_ns = last_entry ? t_entry - last_entry : 0;
    static unsigned long long last_pipes;
    unsigned long long pipes_now = __atomic_load_n(&pipelines_made, __ATOMIC_RELAXED);
    unsigned long long pipe_ns = __atomic_exchange_n(&pipelines_call_ns, 0, __ATOMIC_RELAXED);
    unsigned pipes_delta = (unsigned)(pipes_now - last_pipes);
    if (diag_enabled() && dt_ns > 0) {
        static const long long hist_bounds[] = { 16700000LL, 20000000LL, 25000000LL, 33300000LL, 50000000LL, 100000000LL };
        int bucket = 6;
        for (int i = 0; i < 6; i++) if (dt_ns <= hist_bounds[i]) { bucket = i; break; }
        diag_hist[bucket]++;
        diag_dt_sum += (unsigned long long)dt_ns;
        diag_gap_sum += (unsigned long long)gap_ns;
        diag_acq_sum += (unsigned long long)last_acquire_ns;
        diag_frame_n++;
    }
    // El sleep normal del limitador de FPS (~16 ms a 60) no cuenta como tirón;
    // solo un frame que pierde el objetivo (dt >24 ms) o una fase anormalmente lenta.
    int slow = dt_ns > 24000000LL || gap_ns > 20000000LL || copy_ns > 5000000LL ||
               present_ns > 5000000LL || sleep_ns > 25000000LL || pipe_ns > 3000000LL ||
               last_copy_fence_ns > 5000000LL || last_acquire_ns > 5000000LL;
    if (slow) {
        interval_slow++;
        if (slow_logs < 160 || slow_logs % 30 == 0)
            FRAME_LOG("SLOW f=%u dt=%.1f gap=%.1f acq=%.1f copy=%.1f fence=%.1f submit=%.1f pres=%.1f sleep=%.1f in=%.1f pipe=%u/%.1f fps=%d lim=%d",
                      frames, dt_ns / 1e6, gap_ns / 1e6, last_acquire_ns / 1e6, copy_ns / 1e6,
                      last_copy_fence_ns / 1e6, last_copy_submit_ns / 1e6, present_ns / 1e6,
                      sleep_ns / 1e6, input_ns / 1e6, pipes_delta, pipe_ns / 1e6,
                      hades_fps_choice_now(), limit);
        slow_logs++;
    }
    if (dt_ns > interval_max_dt) interval_max_dt = dt_ns;
    if (gap_ns > interval_max_gap) interval_max_gap = gap_ns;
    if (copy_ns > interval_max_copy) interval_max_copy = copy_ns;
    if (present_ns > interval_max_present) interval_max_present = present_ns;
    if (sleep_ns > interval_max_sleep) interval_max_sleep = sleep_ns;
    if ((long long)pipe_ns > interval_max_pipe) interval_max_pipe = (long long)pipe_ns;
    if (frames && frames % 300 == 0)
        FRAME_LOG("SUMMARY f=%u slow=%u max_dt=%.1f max_gap=%.1f max_copy=%.1f max_pres=%.1f max_sleep=%.1f max_pipe=%.1f",
                  frames, interval_slow, interval_max_dt / 1e6, interval_max_gap / 1e6,
                  interval_max_copy / 1e6, interval_max_present / 1e6, interval_max_sleep / 1e6,
                  interval_max_pipe / 1e6);
    if (frames && frames % 300 == 0) {
        if (diag_enabled()) diag_snapshot();
        interval_slow = 0; interval_max_dt = interval_max_gap = interval_max_copy = interval_max_present = 0;
        interval_max_sleep = interval_max_pipe = 0;
    }
    if (frames == 0) {
        // Experimento de afinidad (apagado por defecto): debug.porthub.hades.affinity=<mascara hex>
        // fija SOLO este hilo (el que presenta) a esos núcleos. Vigilar temperatura: no usar prime
        // de forma sostenida si sube el calor; revertir quitando la propiedad y relanzando.
        static int affinity_done;
        if (!affinity_done) {
            affinity_done = 1;
            char v[PROP_VALUE_MAX];
            if (__system_property_get("debug.porthub.hades.affinity", v) > 0 && v[0]) {
                unsigned long mask = strtoul(v, NULL, 16);
                cpu_set_t set; CPU_ZERO(&set);
                for (int i = 0; i < CPU_SETSIZE; i++) if (mask & (1UL << i)) CPU_SET(i, &set);
                int rc = sched_setaffinity(0, sizeof set, &set);
                FRAME_LOG("affinity mask=%lx rc=%d", mask, rc);
            }
        }
        FRAME_LOG("START fps=%d lim=%d swap_copy=%d real=%u", hades_fps_choice_now(), limit,
                  chain.swap && chain.real_count > GUEST_IMAGES, chain.real_count);
    }
    last_pipes = pipes_now;
    last_entry = t_entry;
    last_exit = t_exit;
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
    ENTRY(vkDeviceWaitIdle, device_wait_idle), ENTRY(vkQueueWaitIdle, queue_wait_idle), ENTRY(vkQueueSubmit, queue_submit),
    DIRECT(vkAllocateCommandBuffers), DIRECT(vkFreeCommandBuffers), DIRECT(vkResetCommandPool),
    DIRECT(vkBeginCommandBuffer), DIRECT(vkEndCommandBuffer), DIRECT(vkResetCommandBuffer),
    ENTRY(vkCreateDescriptorUpdateTemplateKHR, make_DescriptorUpdateTemplate),
    ENTRY(vkDestroyDescriptorUpdateTemplateKHR, drop_DescriptorUpdateTemplate),
    ENTRY(vkUpdateDescriptorSetWithTemplateKHR, NULL),
    DIRECT(vkUpdateDescriptorSetWithTemplate),
    DIRECT(vkAllocateDescriptorSets), DIRECT(vkUpdateDescriptorSets), DIRECT(vkFreeDescriptorSets),
    DIRECT(vkResetDescriptorPool), DIRECT(vkGetFenceStatus), ENTRY(vkWaitForFences, wait_fences), DIRECT(vkResetFences),
    DIRECT(vkGetBufferMemoryRequirements), DIRECT(vkGetImageMemoryRequirements),
    DIRECT(vkGetBufferMemoryRequirements2), DIRECT(vkGetImageMemoryRequirements2),
    ENTRY(vkGetBufferMemoryRequirements2KHR, NULL),
    ENTRY(vkGetImageMemoryRequirements2KHR, NULL),
    DIRECT(vkBindBufferMemory), DIRECT(vkBindImageMemory), DIRECT(vkMapMemory), DIRECT(vkUnmapMemory),
    DIRECT(vkFlushMappedMemoryRanges), DIRECT(vkInvalidateMappedMemoryRanges),
    DIRECT(vkCmdPipelineBarrier), DIRECT(vkCmdClearColorImage), DIRECT(vkCmdClearDepthStencilImage),
    DIRECT(vkCmdCopyBuffer), ENTRY(vkCmdCopyBufferToImage, copy_to_image), DIRECT(vkCmdCopyImageToBuffer),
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
