// Win64 display data for a single landscape output. The CLI probe has no
// Android window. Stop explicitly when the game requests one.
#include "shim.h"
#include <unistd.h>
#include <dlfcn.h>
#include <time.h>
#include <sys/system_properties.h>
#include <android/log.h>
#include <android/native_window.h>

typedef struct { int left, top, right, bottom; } rect_t;
typedef struct { u32 size; rect_t monitor, work; u32 flags; } monitor_t;
typedef struct {
    u32 size;
    WCHAR16 name[32], description[128];
    u32 flags;
    WCHAR16 id[128], key[128];
} display_t;
_Static_assert(sizeof(display_t) == 840, "DISPLAY_DEVICEW");
static const char name[] = "\\\\.\\DISPLAY1";
static rect_t screen = {0, 0, 1280, 720};
static char monitor, dc;

void display_size(int *width, int *height)
{
    if (width) *width = screen.right;
    if (height) *height = screen.bottom;
}

static int enum_devices(const WCHAR16 *parent, u32 index, display_t *out, u32 flags)
{
    (void)flags;
    if (index || !out || out->size < sizeof *out) return 0;
    *out = (display_t){ .size = sizeof *out, .flags = parent ? 3 : 5 };
    u2w(parent ? "\\\\.\\DISPLAY1\\Monitor0" : name, out->name, 32);
    u2w(parent ? "Android Display" : "Android Vulkan", out->description, 128);
    return 1;
}

static int enum_modes(const WCHAR16 *device, u32 index, uint8_t *mode)
{
    (void)device;
    if (!mode || (index && index != UINT32_MAX && index != UINT32_MAX - 1)) return 0;
    uint16_t size;
    memcpy(&size, mode + 68, 2);
    if (size < 188) return 0;
    memset(mode, 0, size);
    u2w(name, (WCHAR16 *)mode, 32);
    memcpy(mode + 68, &size, 2);
    u32 fields = 0x5c0000; // bits per pixel, width, height, refresh rate
    u32 values[] = {32, screen.right, screen.bottom, 0, 60};
    memcpy(mode + 72, &fields, sizeof fields);
    memcpy(mode + 168, values, sizeof values);
    return 1;
}

static int get_rect(void *hwnd, rect_t *out)
{
    (void)hwnd;
    if (!out) return 0;
    *out = screen;
    return 1;
}
static void *primary(void) { return &monitor; }
static void *context(void) { return &dc; }
static int release(void) { return 1; }
static int info(void *handle, monitor_t *out, int wide)
{
    if (handle != &monitor || !out || out->size < sizeof *out) return 0;
    out->monitor = out->work = screen;
    out->flags = 1;
    if (wide && out->size >= sizeof *out + 64) u2w(name, (WCHAR16 *)(out + 1), 32);
    if (!wide && out->size >= sizeof *out + 32) memcpy(out + 1, name, sizeof name);
    return 1;
}
static int info_w(void *h, monitor_t *out) { return info(h, out, 1); }
static int info_a(void *h, monitor_t *out) { return info(h, out, 0); }
static int enum_monitors(u64 hdc, const rect_t *clip, void *cb, u64 data)
{
    rect_t r = screen;
    if (clip) {
        if (clip->left > r.left) r.left = clip->left;
        if (clip->top > r.top) r.top = clip->top;
        if (clip->right < r.right) r.right = clip->right;
        if (clip->bottom < r.bottom) r.bottom = clip->bottom;
        if (r.left >= r.right || r.top >= r.bottom) return 1;
    }
    return cb && bx_call(cb, 4, (u64)&monitor, hdc, (u64)&r, data);
}
static int metric(int key)
{
    switch (key) {
        case 0: case 16: case 78: return screen.right;
        case 1: case 17: case 79: return screen.bottom;
        case 80: return 1;
        default: return 0;
    }
}
static int caps(void *handle, int key)
{
    (void)handle;
    switch (key) {
        case 8: case 118: return screen.right;
        case 10: case 117: return screen.bottom;
        case 12: return 32;
        case 14: return 1;
        case 88: case 90: return 96;
        case 116: return 60;
        default: return 0;
    }
}
static void *wndproc;
static int active;
static int register_window(const u64 *cls)
{
    wndproc = (void *)cls[1];
    return 1;
}
static void *replace_proc(void *hwnd, int key, void *proc)
{
    (void)hwnd;
    if (key != -4) return NULL;
    void *prev = wndproc;
    wndproc = proc;
    return prev;
}
static u64 send(void *hwnd, u32 msg, u64 wp, u64 lp)
{
    return wndproc ? bx_call(wndproc, 4, (u64)hwnd, (u64)msg, wp, lp) : 0;
}
static u64 call_proc(void *proc, void *hwnd, u32 msg, u64 wp, u64 lp)
{
    return proc ? bx_call(proc, 4, (u64)hwnd, (u64)msg, wp, lp) : 0;
}
static ANativeWindow *window_for_rate;
static int requested_rate = -1;

void display_set_native_window(ANativeWindow *window)
{
    __atomic_store_n(&window_for_rate, window, __ATOMIC_RELEASE);
    __atomic_store_n(&requested_rate, -1, __ATOMIC_RELAXED);
}

// Pide al sistema que ajuste el refresco de la pantalla al límite de FPS. Cuando el límite
// coincide con el refresco, el vsync (FIFO) marca el ritmo y el limitador por software no
// tiene que dormir los mismos milisegundos otra vez. Si el dispositivo no lo permite, se
// ignora el resultado y el limitador software sigue actuando como respaldo.
void display_set_frame_rate(int fps)
{
    if (fps < 0) fps = 0;
    ANativeWindow *window = __atomic_load_n(&window_for_rate, __ATOMIC_ACQUIRE);
    if (!window || fps == __atomic_load_n(&requested_rate, __ATOMIC_RELAXED)) return;
    __atomic_store_n(&requested_rate, fps, __ATOMIC_RELAXED);
    // La función vive en libnativewindow.so y es de API 31; se resuelve en tiempo de ejecución.
    typedef int32_t (*set_rate_fn)(ANativeWindow *, float, int8_t);
    static set_rate_fn set_rate;
    if (!set_rate) {
        void *lib = dlopen("libnativewindow.so", RTLD_NOW | RTLD_LOCAL);
        if (lib) set_rate = (set_rate_fn)dlsym(lib, "ANativeWindow_setFrameRate");
    }
    int rc = set_rate ? set_rate(window, (float)fps,
        ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_DEFAULT) : -1;
    __android_log_print(ANDROID_LOG_INFO, "hades_frame", "window frame rate %d rc=%d", fps, rc);
}

static unsigned long long peek_calls, peek_sleeps, peek_sleep_ns;
static int peek_diag_on(void)
{
    static int on = -1;
    if (on < 0) { char v[PROP_VALUE_MAX]; on = __system_property_get("debug.porthub.hades.diag", v) > 0 && v[0] == '1'; }
    return on;
}
void display_peek_take_stats(unsigned long long *calls, unsigned long long *sleeps, unsigned long long *sleep_ns)
{
    *calls = __atomic_exchange_n(&peek_calls, 0, __ATOMIC_RELAXED);
    *sleeps = __atomic_exchange_n(&peek_sleeps, 0, __ATOMIC_RELAXED);
    *sleep_ns = __atomic_exchange_n(&peek_sleep_ns, 0, __ATOMIC_RELAXED);
}
static int peek_adaptive_on(void)
{
    static int on = -1;
    if (on < 0) { char v[PROP_VALUE_MAX]; on = __system_property_get("debug.porthub.hades.peek", v) > 0 && v[0] == '1'; }
    return on;
}
// Sueño base de PeekMessageA en ms (defecto 1): debug.porthub.hades.peekms=2|4|8…
// Subirlo recorta despertares (~543/s a 1 ms) a cambio de latencia de mensajes.
static int peek_sleep_ms(void)
{
    static int ms = -1;
    if (ms < 0) {
        ms = 1;
        char v[PROP_VALUE_MAX];
        if (__system_property_get("debug.porthub.hades.peekms", v) > 0) {
            int n = atoi(v);
            if (n >= 0 && n <= 16) ms = n;
        }
    }
    return ms;
}
static int peek(void)
{
    if (!active && wndproc) {
        active = 1;
        send(&screen, 0x1c, 1, 0); // WM_ACTIVATEAPP
        send(&screen, 6, 1, 0);    // WM_ACTIVATE
        send(&screen, 7, 0, 0);    // WM_SETFOCUS
    }
    // Este shim no tiene cola de mensajes: el motor bombea con PeekMessageA en un bucle
    // cerrado. Sin ceder el hilo, un núcleo queda al 100 %; 1 ms sobra para mensajes.
    // Modo adaptativo (debug.porthub.hades.peek=1): dormir solo si esta llamada llega
    // <250 µs tras salir de la anterior (bucle cerrado real); si el motor hizo trabajo
    // entre medias, el sueño solo añade latencia.
    static long long last_return_ns;
    long long now_ns = 0;
    int diag = peek_diag_on();
    if (diag || peek_adaptive_on()) {
        struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
        now_ns = (long long)ts.tv_sec * 1000000000LL + ts.tv_nsec;
    }
    __atomic_add_fetch(&peek_calls, 1, __ATOMIC_RELAXED);
    int sleep_ms = peek_sleep_ms();
    if (peek_adaptive_on() && last_return_ns && now_ns && now_ns - last_return_ns >= 250000LL) sleep_ms = 0;
    if (sleep_ms) {
        long long t0 = diag ? now_ns : 0;
        usleep((useconds_t)sleep_ms * 1000);
        if (diag) {
            struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
            long long done = (long long)ts.tv_sec * 1000000000LL + ts.tv_nsec;
            __atomic_add_fetch(&peek_sleeps, 1, __ATOMIC_RELAXED);
            __atomic_add_fetch(&peek_sleep_ns, (unsigned long long)(done - t0), __ATOMIC_RELAXED);
            last_return_ns = done;
        }
    } else if (diag) {
        last_return_ns = now_ns;
    }
    return 0;
}
int has_window;
void display_window(int width, int height)
{
    screen.right = width;
    screen.bottom = height;
    has_window = 1;
}
static void *window_requested(void)
{
    fprintf(stderr, "[hades] CreateWindowExW reached, NativeActivity required\n");
    if (!has_window) _Exit(11);
    fprintf(stderr, "[hades] Android window %dx%d\n", screen.right, screen.bottom);
    return &screen;
}
#define USER(n,fn) {"USER32.dll", #n, (void *)(fn), 0}
#define GDI(n,fn) {"GDI32.dll", #n, (void *)(fn), 0}
bx_import_t hades_display[] = {
    USER(RegisterClassW, register_window), USER(SetWindowLongPtrA, replace_proc),
    USER(SendMessageA, send), USER(CallWindowProcA, call_proc), USER(PeekMessageA, peek),
    USER(EnumDisplayDevicesW, enum_devices), USER(EnumDisplaySettingsW, enum_modes),
    USER(MonitorFromWindow, primary), USER(MonitorFromPoint, primary),
    USER(GetMonitorInfoA, info_a), USER(GetMonitorInfoW, info_w),
    USER(EnumDisplayMonitors, enum_monitors), USER(GetSystemMetrics, metric),
    USER(GetClientRect, get_rect), USER(GetWindowRect, get_rect), USER(GetDC, context), USER(ReleaseDC, release), USER(SetProcessDPIAware, release),
    GDI(CreateDCW, context), GDI(GetDeviceCaps, caps), GDI(DeleteDC, release),
    USER(CreateWindowExW, window_requested),
    {0}
};
