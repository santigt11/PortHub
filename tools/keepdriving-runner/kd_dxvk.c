// Loads DXVK's Windows x64 d3d11.dll + dxgi.dll PE images under Box64.
// DXVK implements Direct3D 11 on Vulkan; the Vulkan entry points come from
// the Hades WSI bridge (dispatch.c + wsi.c), which maps Win32 surfaces onto
// the Android window. KeepDriving.exe imports only D3D11CreateDevice.
#include "shim.h"
#include <limits.h>
#include <unistd.h>

extern void shim_add_image(uint8_t *base, size_t size, uint32_t tls_rva);
extern void shim_call_image_callbacks(uint8_t *base, uint32_t reason);
extern void *hades_loader_proc(const char *name);

static pe_image_t dxgi_img, d3d11_img;
static int loaded;

static int find_dll(const char *name, char *out, size_t cap)
{
    const char *dir = getenv("KD_DXVK_DIR");
    if (dir && *dir) {
        snprintf(out, cap, "%s/%s", dir, name);
        if (access(out, R_OK) == 0) return 0;
    }
    const char *dirs[] = {"dxvk", ".", NULL};
    for (int i = 0; dirs[i]; ++i) {
        snprintf(out, cap, "%s/%s", dirs[i], name);
        if (access(out, R_OK) == 0) return 0;
    }
    return -1;
}

static int attach_image(pe_image_t *img, const char *name)
{
    shim_add_image(img->base, img->size, img->tls_rva);
    shim_call_image_callbacks(img->base, 1 /* DLL_PROCESS_ATTACH */);
    if (img->entry_rva) {
        u32 ok = bx_call(img->base + img->entry_rva, 3, (u64)img->base, 1, 0);
        fprintf(stderr, "[kd] DXVK %s DllMain -> %u\n", name, ok);
        if (!ok) return -1;
    }
    return 0;
}

int kd_dxvk_load(void)
{
    if (loaded) return 0;
    char path[PATH_MAX];
    if (find_dll("dxgi.dll", path, sizeof path) || pe_load(path, &dxgi_img)) {
        fprintf(stderr, "[kd] cannot load DXVK dxgi.dll (KD_DXVK_DIR=%s)\n", getenv("KD_DXVK_DIR") ? getenv("KD_DXVK_DIR") : "(null)");
        return -1;
    }
    if (attach_image(&dxgi_img, "dxgi.dll")) return -1;
    if (find_dll("d3d11.dll", path, sizeof path) || pe_load(path, &d3d11_img)) {
        fprintf(stderr, "[kd] cannot load DXVK d3d11.dll\n");
        return -1;
    }
    if (attach_image(&d3d11_img, "d3d11.dll")) return -1;
    fprintf(stderr, "[kd] DXVK loaded: dxgi at %p, d3d11 at %p\n", dxgi_img.base, d3d11_img.base);
    loaded = 1;
    return 0;
}

// PE import hook: d3d11.dll's import of dxgi.dll!CreateDXGIFactory1 must point
// directly at the guest x64 export of the DXVK dxgi PE image.
void *kd_import_override(const char *dll, const char *name)
{
    if (!strcasecmp(dll, "dxgi.dll") && dxgi_img.base) {
        void *p = pe_export(&dxgi_img, name);
        if (!p) fprintf(stderr, "[kd] DXVK dxgi export missing: %s\n", name);
        return p;
    }
    return NULL;
}

u64 kd_dxvk_D3D11CreateDevice(u64 adapter, u64 driverType, u64 software, u64 flags,
                              u64 featureLevels, u64 numLevels, u64 sdkVersion,
                              u64 device, u64 featureLevel, u64 context)
{
    if (kd_dxvk_load()) {
        if (device) *(u64 *)device = 0;
        if (context) *(u64 *)context = 0;
        if (featureLevel) *(u32 *)featureLevel = 0;
        return 0x80004005;
    }
    void *fn = pe_export(&d3d11_img, "D3D11CreateDevice");
    if (!fn) return 0x80004005;
    u64 hr = bx_call(fn, 10, adapter, driverType, software, flags, featureLevels,
                     numLevels, sdkVersion, device, featureLevel, context);
    fprintf(stderr, "[kd] DXVK D3D11CreateDevice -> 0x%08x (device=%p ctx=%p level=0x%x)\n",
            (u32)hr, device ? (void *)*(u64 *)device : NULL, context ? (void *)*(u64 *)context : NULL,
            featureLevel ? *(u32 *)featureLevel : 0);
    return hr;
}
