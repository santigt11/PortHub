// Bink ships with the game. Its x64 functions already use the guest ABI,
// so bind the PE imports directly rather than passing through a native call.
#include "shim.h"
#include "movie_path.h"
#include <unistd.h>
#include <limits.h>
#include <pthread.h>

static pe_image_t video;
static int loaded;

void hades_register_pe(const char *path, const void *base, size_t size);

void *video_export(bx_import_t *im)
{
    if (!strcasecmp(im->dll, "bink2w64.dll") && !access("bink2w64.dll", R_OK)) {
        if (!loaded) {
            if (pe_load("bink2w64.dll", &video) || video.tls_rva || !video.export_rva)
                _Exit(15);
            // Bink también es código x64 invitado: registrarlo para que DynaCache guarde su JIT.
            hades_register_pe("bink2w64.dll", video.base, video.size);
            loaded = 1;
        }
        void *fn = pe_export(&video, im->name);
        if (!fn) { fprintf(stderr, "[hades] missing Bink export %s\n", im->name); _Exit(15); }
        return fn;
    }
    return NULL;
}
int video_attach(void)
{
    if (!loaded || !video.entry_rva) return 1;
    int ok = bx_call(video.base + video.entry_rva, 3, (u64)video.base, (u64)1, (u64)0);
    fprintf(stderr, "[hades] Bink DllMain returned %d\n", ok);
    return ok;
}

typedef u64 (*open_t)(u64,u64,u64,u64,u64,u64,u64);
static void *cached_createfilew;
static pthread_once_t createfilew_once = PTHREAD_ONCE_INIT;
static void init_createfilew(void)
{
    for (bx_import_t *p = shim_misc_table; p->name; ++p)
        if (!strcmp(p->name, "CreateFileW")) { cached_createfilew = p->fn; return; }
}
static u64 open_file(const char *path, u64 access, u64 share, u64 attr, u64 disp, u64 flags, u64 tmpl)
{
    pthread_once(&createfilew_once, init_createfilew);
    if (!cached_createfilew) return INVALID_HANDLE;
    open_t open_fn = (open_t)cached_createfilew;
    char movie[PATH_MAX];
    const char *ext = strrchr(path, '.');
    if (ext && !strcasecmp(ext, ".bik")) {
        const char *slash = strrchr(path, '/'), *bslash = strrchr(path, '\\');
        const char *base = slash > bslash ? slash : bslash;
        if (!base) {
            int n = snprintf(movie, sizeof movie, "Content/Movies/720p/%s", path);
            if (n < 0 || (size_t)n >= sizeof movie) return INVALID_HANDLE;
            path = movie;
        } else if (!strstr(path, "\\720p\\") && !strstr(path, "/720p/")) {
            // Keep the original path first for other installs and mods.
            WCHAR16 *wide = u2w_dup(path);
            u64 h = open_fn((u64)wide, access, share, attr, disp, flags, tmpl);
            free(wide);
            if (h != INVALID_HANDLE) return h;
            if (!movie_720p_fallback(path, movie, sizeof movie)) {
                if (*path == '/' || strchr(path, ':')) return INVALID_HANDLE;
                int n = snprintf(movie, sizeof movie, "Content/Movies/720p/%s", base + 1);
                if (n < 0 || (size_t)n >= sizeof movie) return INVALID_HANDLE;
            }
            path = movie;
        }
    }
    WCHAR16 *wide = u2w_dup(path);
    u64 h = open_fn((u64)wide, access, share, attr, disp, flags, tmpl);
    free(wide);
    return h;
}

// The shared shim delegates HeapAlloc/HeapFree to bionic malloc/free.
static void *new_heap(void) { return malloc(1); }
static int drop_heap(void *h) { free(h); return 1; }
static void startup_info(void *si) { memset(si, 0, 104); *(u32 *)si = 104; }
static char *empty_env(void) { return calloc(2, 1); }
static int free_env(char *env) { free(env); return 1; }
static void *cached_waitone, *cached_semaphore;
static pthread_once_t core_imports_once = PTHREAD_ONCE_INIT;
static void init_core_imports(void)
{
    for (bx_import_t *p = shim_core_table; p->name; ++p) {
        if (!strcmp(p->name, "WaitForSingleObjectEx")) cached_waitone = p->fn;
        else if (!strcmp(p->name, "CreateSemaphoreW")) cached_semaphore = p->fn;
    }
}
static u64 wait_one(u64 h, u64 ms)
{
    pthread_once(&core_imports_once, init_core_imports);
    return cached_waitone ? ((u64 (*)(u64,u64,u64))cached_waitone)(h, ms, 0) : WAIT_FAILED;
}
static u64 semaphore(u64 sa, u64 initial, u64 max, u64 name)
{
    (void)name;
    pthread_once(&core_imports_once, init_core_imports);
    return cached_semaphore ? ((u64 (*)(u64,u64,u64,u64))cached_semaphore)(sa, initial, max, 0) : 0;
}
bx_import_t video_imports[] = {
    {"KERNEL32.dll", "WaitForSingleObject", (void *)wait_one, 0},
    {"KERNEL32.dll", "CreateSemaphoreA", (void *)semaphore, 0},
    {"KERNEL32.dll", "HeapCreate", (void *)new_heap, 0},
    {"KERNEL32.dll", "HeapDestroy", (void *)drop_heap, 0},
    {"KERNEL32.dll", "GetStartupInfoA", (void *)startup_info, 0},
    {"KERNEL32.dll", "GetEnvironmentStrings", (void *)empty_env, 0},
    {"KERNEL32.dll", "FreeEnvironmentStringsA", (void *)free_env, 0},
    {"KERNEL32.dll", "CreateFileA", (void *)open_file, 0},
    {0}
};
