// SDL2 stand-ins for Hades II: the game uses SDL only for game controllers, a few events and the mouse position.
// One controller (the device's built-in pad) is reported, fed from Android input by the host (host.c) through m0_pad.
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <time.h>
#include "m0.h"

struct m0_pad m0_pad;   // written by the host's input thread

enum { EV_JOYADDED = 0x605, EV_CAXIS = 0x650, EV_CBDOWN = 0x651, EV_CBUP = 0x652, EV_CADDED = 0x653 };

static uint32_t ticks(void) {
    struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t);
    static time_t t0; if (!t0) t0 = t.tv_sec;
    return (uint32_t)((t.tv_sec - t0) * 1000 + t.tv_nsec / 1000000);
}

static int sdl_init(uint32_t f) { (void)f; return 0; }
static int sdl_videoinit(const char *d) { (void)d; return 0; }
static const char *sdl_geterror(void) { return ""; }
static void sdl_nop(void) {}
static int sdl_sethint(const char *n, const char *v) { (void)n; (void)v; return 1; }
static const char *sdl_platform(void) { return "Mac OS X"; }
static void sdl_version(uint8_t *v) { v[0] = 2; v[1] = 30; v[2] = 0; }
static char g_win[64];
static void *sdl_windowfrom(const void *p) { (void)p; return g_win; }
static int sdl_showcursor(int t) { (void)t; return 0; }
static void *sdl_rwfromfile(const char *f, const char *m) { (void)f; (void)m; return NULL; }
static int sdl_addmappings_rw(void *rw, int fr) { (void)rw; (void)fr; return 0; }
static int sdl_addmapping(const char *m) { (void)m; return 1; }
static void sdl_free(void *p) { free(p); }

// controller handle: any non-NULL pointer; the joystick is the same object + 1
static char g_ctl[64];
#define IS_CTL(c) ((c) == (void *)g_ctl || (c) == (void *)(g_ctl + 1))

static int16_t axis_now(int a) { return a >= 0 && a < 6 ? __atomic_load_n(&m0_pad.axis[a], __ATOMIC_RELAXED) : 0; }
static uint32_t g_last_btn;   // buttons as last reported to the game
static int btn_now(int b) { return b >= 0 && b < 32 ? (int)(((__atomic_load_n(&m0_pad.buttons, __ATOMIC_RELAXED) | g_last_btn) >> b) & 1) : 0; }   // g_last_btn: latched presses stay visible for one frame

// events: device-added once, then button/axis changes since the last poll
static int g_added;
static int16_t g_last_axis[6];
static int g_qn, g_qi;
static uint8_t g_q[64][56];
static void q_fill(void) {
    g_qn = g_qi = 0;
    if (!__atomic_load_n(&m0_pad.connected, __ATOMIC_RELAXED)) return;
    if (!g_added) {
        g_added = 1;
        uint8_t *e = g_q[g_qn++]; memset(e, 0, 56);
        *(uint32_t *)e = EV_JOYADDED; *(uint32_t *)(e + 4) = ticks(); *(int32_t *)(e + 8) = 0;
        e = g_q[g_qn++]; memset(e, 0, 56);
        *(uint32_t *)e = EV_CADDED; *(uint32_t *)(e + 4) = ticks(); *(int32_t *)(e + 8) = 0;
        return;
    }
    // a press shorter than a frame still shows as down once (then up at the next poll)
    uint32_t b = __atomic_load_n(&m0_pad.buttons, __ATOMIC_RELAXED) | __atomic_exchange_n(&m0_pad.latched, 0, __ATOMIC_RELAXED), ch = b ^ g_last_btn;
    for (int i = 0; i < 21 && g_qn < 64; i++) if (ch & (1u << i)) {
        uint8_t *e = g_q[g_qn++]; memset(e, 0, 56);
        int down = (b >> i) & 1;
        *(uint32_t *)e = down ? EV_CBDOWN : EV_CBUP; *(uint32_t *)(e + 4) = ticks(); *(int32_t *)(e + 8) = 0;
        e[12] = (uint8_t)i; e[13] = (uint8_t)down;
    }
    g_last_btn = b;
    for (int a = 0; a < 6 && g_qn < 64; a++) {
        int16_t v = axis_now(a);
        if (v == g_last_axis[a]) continue;
        uint8_t *e = g_q[g_qn++]; memset(e, 0, 56);
        *(uint32_t *)e = EV_CAXIS; *(uint32_t *)(e + 4) = ticks(); *(int32_t *)(e + 8) = 0;
        e[12] = (uint8_t)a; *(int16_t *)(e + 16) = v;
        g_last_axis[a] = v;
    }
}
static int sdl_pollevent(void *ev) {
    static int logged; if (!logged) { logged = 1; fprintf(stderr, "m0: sdl: first PollEvent\n"); }
    if (g_qi >= g_qn) q_fill();
    if (g_qi < g_qn && getenv("H2_PAD_LOG")) fprintf(stderr, "m0: sdl: event %#x\n", *(uint32_t *)g_q[g_qi]);
    if (g_qi >= g_qn) return 0;
    if (!ev) return 1;   // peek
    memcpy(ev, g_q[g_qi++], 56);
    return 1;
}
static uint32_t sdl_mousestate(int *x, int *y) {
    if (x) *x = __atomic_load_n(&m0_pad.touch_x, __ATOMIC_RELAXED);
    if (y) *y = __atomic_load_n(&m0_pad.touch_y, __ATOMIC_RELAXED);
    return __atomic_load_n(&m0_pad.touch_down, __ATOMIC_RELAXED) ? 1 : 0;
}

static void *gc_open(int i) { fprintf(stderr, "m0: sdl: GameControllerOpen(%d)\n", i); return i == 0 ? g_ctl : NULL; }
static void gc_close(void *c) { (void)c; }
static int gc_attached(void *c) { return IS_CTL(c) && __atomic_load_n(&m0_pad.connected, __ATOMIC_RELAXED); }
static int32_t gc_axis(void *c, int a) {   // int32: the game converts w0 as a full 32-bit int
    static int seen[6];
    int32_t v = IS_CTL(c) ? axis_now(a) : 0;
    if (a == 1) {   // log each up/down deflection the game sees, with its peak (debug)
        static int st; static int16_t pk; int d = v < -8000 ? 1 : v > 8000 ? 2 : 0;
        if (d && d == st && (v < 0 ? -v : v) > (pk < 0 ? -pk : pk)) pk = v;
        if (d != st) { if (st) fprintf(stderr, "m0: sdl: game saw left stick %s, peak %d\n", st == 1 ? "up" : "down", pk); st = d; pk = v; }
    }
    (void)seen;
    return v;
}
static uint32_t gc_button(void *c, int b) { static int l; if (!l) { l = 1; fprintf(stderr, "m0: sdl: first GetButton(%p, %d)\n", c, b); } return IS_CTL(c) ? (uint32_t)btn_now(b) : 0; }
static void *gc_joystick(void *c) { return IS_CTL(c) ? g_ctl + 1 : NULL; }
static int gc_playerindex(void *c) { (void)c; return 0; }
static void gc_setplayerindex(void *c, int i) { (void)c; (void)i; }
static uint64_t gc_steamhandle(void *c) { (void)c; return 0; }
static int gc_type(void *c) { (void)c; return 2; }   // SDL_CONTROLLER_TYPE_XBOXONE: Xbox button prompts (A bottom, like the Retroid)
static const char *gc_name(void *c) { (void)c; return "Xbox Controller"; }
static int gc_rumble(void *c, uint16_t lo, uint16_t hi, uint32_t ms) { (void)c; (void)lo; (void)hi; (void)ms; return 0; }
static int js_power(void *j) { (void)j; return 4; }   // SDL_JOYSTICK_POWER_WIRED
static uint32_t js_button(void *j, int b) { return IS_CTL(j) ? (uint32_t)btn_now(b) : 0; }   // same Xbox bit numbering as the controller getter
static int32_t js_devinstance(int i) { return i == 0 ? 0 : -1; }
static int32_t js_instance(void *j) { (void)j; return 0; }
struct guid { uint8_t d[16]; };
static const struct guid g_guid = { { 0x03, 0, 0, 0, 0x5e, 0x04, 0, 0, 0x8e, 0x02, 0, 0, 0, 0, 0x72, 0 } };   // Xbox 360 pad
static struct guid js_guid(void *j) { (void)j; return g_guid; }
static void js_guidstring(struct guid g, char *out, int n) {
    static const char hx[] = "0123456789abcdef";
    int k = 0;
    for (int i = 0; i < 16 && k + 2 < n; i++) { out[k++] = hx[g.d[i] >> 4]; out[k++] = hx[g.d[i] & 15]; }
    if (n > 0) out[k < n ? k : n - 1] = 0;
}
static uint32_t js_product(void *j) { (void)j; return 0x028e; }
static uint32_t js_vendor(void *j) { (void)j; return 0x045e; }
static int js_hasled(void *j) { (void)j; return 0; }
static int js_setled(void *j, uint8_t r, uint8_t g, uint8_t b) { (void)j; (void)r; (void)g; (void)b; return -1; }

#define S(n, f) { n, (void *)(f) }
const struct m0_shim m0_sdl_shims[] = {
    S("_SDL_Init", sdl_init), S("_SDL_VideoInit", sdl_videoinit), S("_SDL_GetError", sdl_geterror), S("_SDL_ClearError", sdl_nop),
    S("_SDL_SetHint", sdl_sethint), S("_SDL_GetPlatform", sdl_platform), S("_SDL_GetVersion", sdl_version),
    S("_SDL_CreateWindowFrom", sdl_windowfrom), S("_SDL_ShowCursor", sdl_showcursor), S("_SDL_RWFromFile", sdl_rwfromfile),
    S("_SDL_GameControllerAddMappingsFromRW", sdl_addmappings_rw), S("_SDL_GameControllerAddMapping", sdl_addmapping),
    S("_SDL_free", sdl_free), S("_SDL_LogSetAllPriority", sdl_nop), S("_SDL_LogSetOutputFunction", sdl_nop),
    S("_SDL_PollEvent", sdl_pollevent), S("_SDL_GetMouseState", sdl_mousestate), S("_SDL_GameControllerUpdate", sdl_nop),
    S("_SDL_GameControllerOpen", gc_open), S("_SDL_GameControllerClose", gc_close), S("_SDL_GameControllerGetAttached", gc_attached),
    S("_SDL_GameControllerGetAxis", gc_axis), S("_SDL_GameControllerGetButton", gc_button),
    S("_SDL_GameControllerGetJoystick", gc_joystick), S("_SDL_GameControllerGetPlayerIndex", gc_playerindex),
    S("_SDL_GameControllerSetPlayerIndex", gc_setplayerindex), S("_SDL_GameControllerGetSteamHandle", gc_steamhandle),
    S("_SDL_GameControllerGetType", gc_type), S("_SDL_GameControllerName", gc_name), S("_SDL_GameControllerRumble", gc_rumble),
    S("_SDL_JoystickCurrentPowerLevel", js_power), S("_SDL_JoystickGetButton", js_button),
    S("_SDL_JoystickGetDeviceInstanceID", js_devinstance), S("_SDL_JoystickInstanceID", js_instance),
    S("_SDL_JoystickGetGUID", js_guid), S("_SDL_JoystickGetGUIDString", js_guidstring),
    S("_SDL_JoystickGetProduct", js_product), S("_SDL_JoystickGetVendor", js_vendor),
    S("_SDL_JoystickHasLED", js_hasled), S("_SDL_JoystickSetLED", js_setled),
    { NULL, NULL }
};
