#include "shim.h"
#include "wsi.h"
#include <sys/system_properties.h>

static pe_image_t *engine;
extern u64 (*shim_proc_hook)(u64, const char *);
extern u64 (*shim_dll_hook)(const char *);
static int vulkan_handle, winmm_handle, kernel_handle;

static u64 module_handle(const char *name)
{
    if (name && (!strcasecmp(name, "kernel32") || !strcasecmp(name, "kernel32.dll")))
        return (u64)&kernel_handle;
    return 0;
}
// Android monotonic timers already have sub-millisecond precision.
static int period(u32 ms) { return ms >= 1 && ms <= 1000 ? 0 : 97; }
static bx_import_t timing[] = {
    {"winmm.dll", "timeBeginPeriod", (void *)period, 0},
    {"winmm.dll", "timeEndPeriod", (void *)period, 0}
};
void *hades_loader_proc(const char *name);

static u64 load_library(const char *path)
{
    const char *name = strrchr(path, '\\');
    name = name ? name + 1 : path;
    fprintf(stderr, "[hades] load %s\n", name);
    if (!strcasecmp(name, "EngineWin64sv.dll")) return (u64)engine->base;
    if (!strcasecmp(name, "winmm.dll")) return (u64)&winmm_handle;
    if (!strcasecmp(name, "vulkan-1.dll")) return (u64)&vulkan_handle;
    return 0;
}

static u64 lookup(u64 module, const char *name)
{
    if (module == (u64)engine->base) {
        fprintf(stderr, "[hades] engine export %s\n", name);
        return (u64)pe_export(engine, name);
    }
    if (module == (u64)&winmm_handle) {
        for (unsigned i = 0; i < 2; ++i)
            if (!strcmp(name, timing[i].name)) return (u64)bx_import_bridge(&timing[i]);
    }
    if (module == (u64)&vulkan_handle) return (u64)hades_loader_proc(name);
    return 0;
}

// Exercise the guest-to-native calling convention and the actual loader even
// without a NativeActivity window. Only present to an offscreen ImageReader.
int present_test(VkInstance, VkPhysicalDevice);
int test_vulkan(void)
{
    const char *names[] = {"VK_KHR_surface", "VK_KHR_win32_surface"};
    VkInstanceCreateInfo info = {
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .enabledExtensionCount = 2, .ppEnabledExtensionNames = names
    };
    VkInstance instance = VK_NULL_HANDLE;
    VkResult r = bx_call(hades_wsi_proc("vkCreateInstance"), 3, (u64)&info, (u64)0, (u64)&instance);
    if (r != VK_SUCCESS) { fprintf(stderr, "[hades] vkCreateInstance: %d\n", r); return 1; }
    u32 count = 1;
    VkPhysicalDevice device;
    r = vkEnumeratePhysicalDevices(instance, &count, &device);
    if ((r == VK_SUCCESS || r == VK_INCOMPLETE) && count) {
        VkPhysicalDeviceProperties p;
        VkPhysicalDeviceFeatures f;
        vkGetPhysicalDeviceProperties(device, &p);
        vkGetPhysicalDeviceFeatures(device, &f);
        fprintf(stderr, "[hades] Vulkan GPU %s, BC %u, ASTC %u\n", p.deviceName,
                f.textureCompressionBC, f.textureCompressionASTC_LDR);
        if (present_test(instance, device)) count = 0;
    }
    bx_call(hades_wsi_proc("vkDestroyInstance"), 2, (u64)instance, (u64)0);
    return !count || (r != VK_SUCCESS && r != VK_INCOMPLETE);
}

int audio_ready(void);
// Experimentos del motor tras propiedades (apagados = comportamiento actual):
// debug.porthub.hades.loader=multi carga recursos en varios hilos;
// debug.porthub.hades.deferred=1 añade /UseDeferredResourceCreation=true.
static char loader_arg[48] = "/UseResourceLoaderSingleThread=true";
static char deferred_arg[] = "/UseDeferredResourceCreation=true";
static int use_deferred;
static void init_engine_args(void)
{
    static int hecho;
    if (hecho) return;
    hecho = 1;
    char v[PROP_VALUE_MAX];
    if (__system_property_get("debug.porthub.hades.loader", v) > 0 && !strcmp(v, "multi"))
        snprintf(loader_arg, sizeof loader_arg, "/UseResourceLoaderSingleThread=false");
    use_deferred = __system_property_get("debug.porthub.hades.deferred", v) > 0 && v[0] == '1';
}
static char *args[] = {"Hades.exe", "/UseAnalytics=false", "/UseNativeAnalytics=false",
                       "/UseTelemetry=false", "/UseSound=false", "/DisableAudio=true",
                       "/DirectLoadShell=true", loader_arg, NULL, NULL};
static char cmdline_buf[512];
static const char *command_line(void)
{
    init_engine_args();
    const char *deferred = use_deferred ? " /UseDeferredResourceCreation=true" : "";
    if (audio_ready())
        snprintf(cmdline_buf, sizeof cmdline_buf, "Hades.exe /UseAnalytics=false /UseNativeAnalytics=false "
            "/UseTelemetry=false /UseSound=true /DisableAudio=false /DirectLoadShell=true %s%s", loader_arg, deferred);
    else
        snprintf(cmdline_buf, sizeof cmdline_buf, "Hades.exe /UseAnalytics=false /UseNativeAnalytics=false "
            "/UseTelemetry=false /UseSound=false /DisableAudio=true /DirectLoadShell=true %s%s", loader_arg, deferred);
    return cmdline_buf;
}
static char **argp = args;
static int nargs = sizeof args / sizeof args[0] - 1, commode;
static int *argc_ptr(void) { return &nargs; }
static char ***argv_ptr(void) { return &argp; }
static int *commode_ptr(void) { return &commode; }

bx_import_t hades_launch[] = {
    {"KERNEL32.dll", "GetModuleHandleA", (void *)module_handle, 0},
    {"KERNEL32.dll", "GetCommandLineA", (void *)command_line, 0},
    {"KERNEL32.dll", "LoadLibraryA", (void *)load_library, 0},
    {"api-ms-win-crt-runtime-l1-1-0.dll", "__p___argc", (void *)argc_ptr, 0},
    {"api-ms-win-crt-runtime-l1-1-0.dll", "__p___argv", (void *)argv_ptr, 0},
    {"api-ms-win-crt-stdio-l1-1-0.dll", "__p__commode", (void *)commode_ptr, 0},
    {0}
};

void hades_register_pe(const char *path, const void *base, size_t size);

int launch(pe_image_t *img)
{
    pe_image_t exe = {0};
    if (pe_load("Hades.exe", &exe) || !exe.entry_rva || exe.tls_rva) return 8;
    hades_register_pe("Hades.exe", exe.base, exe.size);
    engine = img;
    if (audio_ready()) {
        args[4] = "/UseSound=true";
        args[5] = "/DisableAudio=false";
    }
    shim_proc_hook = lookup;
    shim_dll_hook = load_library;
    init_engine_args();
    if (use_deferred) { args[8] = deferred_arg; nargs = 9; } else { args[8] = NULL; nargs = 8; }
    fprintf(stderr, "[hades] entering Hades.exe: %s\n", command_line());
    u32 code = bx_call(exe.base + exe.entry_rva, 0);
    fprintf(stderr, "[hades] exe returned %u\n", code);
    return 9; // A game boot needs a real window and a running event loop.
}
