// Native plugins of the Windows build, as GameAssembly's LoadLibrary / GetProcAddress see them.
//  - FMOD: forwarded to FMOD's arm64 libraries when RunnerActivity has loaded them; otherwise a silent FMOD where
//    every call reports FMOD_OK, objects are fake handles and banks read "loaded", so the game runs without sound.
//  - steam_api: a stand-in where Steam is there only once Steam itself confirmed the game to PortHub.
// Windows x64 arguments: rcx rdx r8 r9, then the stack.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <pthread.h>
#include <android/log.h>
#include <sys/mman.h>
#include "bx.h"
typedef uint64_t u64;
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "porthub-il2cpp", __VA_ARGS__)

extern u64 (*shim_dll_hook)(const char* name);
extern u64 (*shim_proc_hook)(u64 mod, const char* name);
#define FAKE_MOD 0x7f00f0d00000ull

static u64 new_handle(void) { return (u64)calloc(1, 64); }

// handle -> user data
static struct { u64 h, v; } ud[4096]; static int nud; static pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
static void ud_set(u64 h, u64 v)
{
    pthread_mutex_lock(&mu);
    for (int i = 0; i < nud; i++) if (ud[i].h == h) { ud[i].v = v; pthread_mutex_unlock(&mu); return; }
    if (nud < 4096) { ud[nud].h = h; ud[nud].v = v; nud++; }
    pthread_mutex_unlock(&mu);
}
static u64 ud_get(u64 h)
{
    u64 v = 0; pthread_mutex_lock(&mu);
    for (int i = 0; i < nud; i++) if (ud[i].h == h) { v = ud[i].v; break; }
    pthread_mutex_unlock(&mu); return v;
}

static u64 arg(u64* g, int i)
{
    switch (i) { case 0: return g[1]; case 1: return g[2]; case 2: return g[8]; case 3: return g[9]; }
    return *(u64*)(g[4] + 8 + 8 * i);   // rsp: return address, 32-byte home area, then arg 4...
}
static void put_handle(u64 p) { if (p) *(u64*)p = new_handle(); }
static void put_int(u64 p, int v) { if (p) *(int*)p = v; }

enum { OK, OUT_H, OUT_INT, ISVALID, SET_UD, GET_UD, PATH, FMOD_VERSION };
typedef struct { const char* name; int kind; int argi; int val; } rule_t;
// argi: which argument the result goes to
static const rule_t rules[] = {
    {"FMOD_Studio_System_Create", OUT_H, 0},
    {"FMOD5_System_Create", OUT_H, 0},
    {"FMOD_Studio_System_GetCoreSystem", OUT_H, 1},
    {"FMOD_Studio_System_LoadBankFile", OUT_H, 3},
    {"FMOD_Studio_System_LoadBankMemory", OUT_H, 5},
    {"FMOD_Studio_System_LoadBankCustom", OUT_H, 3},
    {"FMOD_Studio_System_GetBank", OUT_H, 2},
    {"FMOD_Studio_System_GetBankByID", OUT_H, 2},
    {"FMOD_Studio_System_GetEvent", OUT_H, 2},
    {"FMOD_Studio_System_GetEventByID", OUT_H, 2},
    {"FMOD_Studio_System_GetBus", OUT_H, 2},
    {"FMOD_Studio_System_GetBusByID", OUT_H, 2},
    {"FMOD_Studio_System_GetVCA", OUT_H, 2},
    {"FMOD_Studio_System_GetVCAByID", OUT_H, 2},
    {"FMOD_Studio_EventDescription_CreateInstance", OUT_H, 1},
    {"FMOD_Studio_EventInstance_GetDescription", OUT_H, 1},
    {"FMOD_Studio_Bus_GetChannelGroup", OUT_H, 1},
    {"FMOD5_System_GetMasterChannelGroup", OUT_H, 1},
    {"FMOD5_System_CreateChannelGroup", OUT_H, 2},
    {"FMOD5_System_CreateSound", OUT_H, 4},
    {"FMOD5_System_CreateStream", OUT_H, 4},
    {"FMOD5_System_CreateDSPByType", OUT_H, 2},
    {"FMOD5_System_PlaySound", OUT_H, 4},
    {"FMOD_Studio_Bank_GetLoadingState", OUT_INT, 1, 3},          // FMOD_STUDIO_LOADING_STATE_LOADED
    {"FMOD_Studio_Bank_GetSampleLoadingState", OUT_INT, 1, 3},
    {"FMOD_Studio_EventDescription_GetSampleLoadingState", OUT_INT, 1, 3},
    {"FMOD_Studio_EventInstance_GetPlaybackState", OUT_INT, 1, 2}, // FMOD_STUDIO_PLAYBACK_STOPPED
    {"FMOD5_System_GetVersion", FMOD_VERSION, 1},
    {"FMOD_Studio_System_IsValid", ISVALID}, {"FMOD_Studio_EventDescription_IsValid", ISVALID},
    {"FMOD_Studio_EventInstance_IsValid", ISVALID}, {"FMOD_Studio_Bus_IsValid", ISVALID},
    {"FMOD_Studio_VCA_IsValid", ISVALID}, {"FMOD_Studio_Bank_IsValid", ISVALID},
    {"FMOD_Studio_CommandReplay_IsValid", ISVALID},
    {"FMOD_Studio_System_SetUserData", SET_UD}, {"FMOD_Studio_System_GetUserData", GET_UD},
    {"FMOD_Studio_EventDescription_SetUserData", SET_UD}, {"FMOD_Studio_EventDescription_GetUserData", GET_UD},
    {"FMOD_Studio_EventInstance_SetUserData", SET_UD}, {"FMOD_Studio_EventInstance_GetUserData", GET_UD},
    {"FMOD_Studio_Bank_SetUserData", SET_UD}, {"FMOD_Studio_Bank_GetUserData", GET_UD},
    {"FMOD5_System_SetUserData", SET_UD}, {"FMOD5_System_GetUserData", GET_UD},
    {"FMOD_Studio_EventDescription_GetPath", PATH}, {"FMOD_Studio_Bank_GetPath", PATH},
    {"FMOD_Studio_Bus_GetPath", PATH}, {"FMOD_Studio_VCA_GetPath", PATH},
    {"FMOD_Studio_System_LookupPath", PATH},
    {NULL}
};
static unsigned fmod_version = 0x00020203;

typedef struct { const rule_t* r; char name[96]; int logged; } stub_t;
static void handler(void* emu, void* data)
{
    stub_t* s = data; u64* g = bx_emu_gpr(emu); const rule_t* r = s->r;
    if (!s->logged) { s->logged = 1; LOG("[fmodstub] %s", s->name); }
    u64 ret = 0;
    switch (r ? r->kind : OK)
    {
    case OUT_H: put_handle(arg(g, r->argi)); break;
    case OUT_INT: put_int(arg(g, r->argi), r->val); break;
    case FMOD_VERSION: put_int(arg(g, 1), (int)fmod_version); break;
    case ISVALID: ret = arg(g, 0) != 0; break;
    case SET_UD: ud_set(arg(g, 0), arg(g, 1)); break;
    case GET_UD: if (arg(g, 1)) *(u64*)arg(g, 1) = ud_get(arg(g, 0)); break;
    case PATH:
    {
        // (handle, char* path, int size, int* retrieved): empty string
        if (arg(g, 1) && (int)arg(g, 2) > 0) *(char*)arg(g, 1) = 0;
        put_int(arg(g, 3), 1);
        break;
    }
    }
    g[0] = ret;
}


// ---- Real FMOD: when RunnerActivity has loaded FMOD's arm64 libraries, the game's FMOD calls go to them ----
// Signatures come from the game's own P/Invoke declarations, read from its metadata (bridge_pinvoke_sig). Windows x64 passes argument i (< 4) in
// rcx/rdx/r8/r9 or xmm<i> for a float, the rest on the stack; arm64 fills x0-x7 and v0-v7 separately.
#include <dlfcn.h>
#include <unistd.h>
uint64_t bx_ncall(void* fn, const u64* x, const u64* v, const u64* stk, size_t nstk, u64* ret);
void bridge_ensure(void);
const char* bridge_pinvoke_sig(const char* ns, const char* name);
const char* loader_cfg(const char* key);
const char* loader_root(void);
int loader_trace(const char* what, char* filter, size_t fcap);
static void* h_core; static void* h_studio;
typedef struct { void* fn; const char* sig; char name[96]; int calls; } real_t;

// x86 callback -> native function FMOD can call (integer arguments only, which all of the game's callbacks are)
#define NTRAMP 64
static u64 tramp_x86[NTRAMP]; static int ntramp; static pthread_mutex_t tmu = PTHREAD_MUTEX_INITIALIZER;
static u64 tramp_call(int i, u64 a, u64 b, u64 c, u64 d, u64 e, u64 f)
{
    bridge_ensure();
    return bx_call((void*)tramp_x86[i], 6, a, b, c, d, e, f);
}
// Two octal digits name each slot, as in tr10 for slot 8.
#define T(i) static u64 tr##i(u64 a, u64 b, u64 c, u64 d, u64 e, u64 f) { return tramp_call(0##i, a, b, c, d, e, f); }
#define T8(i) T(i##0) T(i##1) T(i##2) T(i##3) T(i##4) T(i##5) T(i##6) T(i##7)
T8(0) T8(1) T8(2) T8(3) T8(4) T8(5) T8(6) T8(7)
#define R8(i) tr##i##0, tr##i##1, tr##i##2, tr##i##3, tr##i##4, tr##i##5, tr##i##6, tr##i##7
static void* const tramps[NTRAMP] = { R8(0), R8(1), R8(2), R8(3), R8(4), R8(5), R8(6), R8(7) };
static u64 wrap_cb(u64 x86)
{
    if (!x86) return 0;
    pthread_mutex_lock(&tmu);
    for (int i = 0; i < ntramp; i++) if (tramp_x86[i] == x86) { pthread_mutex_unlock(&tmu); return (u64)tramps[i]; }
    if (ntramp == NTRAMP) { pthread_mutex_unlock(&tmu); LOG("[fmod] out of callback trampolines"); return 0; }
    tramp_x86[ntramp] = x86; u64 r = (u64)tramps[ntramp++];
    pthread_mutex_unlock(&tmu);
    return r;
}

// Bank files: the game asks for <streamingAssetsPath>/<name>.bank (inside the APK's assets on Android); they are in
// a folder on the device instead: banks= in il2cpp.properties, else <game folder>/<data folder>/StreamingAssets.
static char bank_dir[512];
static __thread char bank_path[512];
static u64 map_bank(u64 p)
{
    if (!p) return p;
    const char* s = (const char*)p; const char* b = s;
    for (const char* q = s; *q; q++) if (*q == '/' || *q == 0x5c) b = q + 1;
    snprintf(bank_path, sizeof bank_path, "%s%s", bank_dir, b);
    return (u64)bank_path;
}

static int trace_fmod;
// Copia segura de una cadena de argumento para el log: algunos argumentos son enteros pequeños (p. ej. la
// versión de cabecera de FMOD_Studio_System_Create), no punteros; mincore evita leer direcciones no mapeadas.
static void safe_cstr(u64 p, char* out, int cap)
{
    out[0] = 0;
    if (cap <= 0 || p < 0x100000000ULL || p >= 0x0000800000000000ULL) return;
    long ps = sysconf(_SC_PAGESIZE); if (ps <= 0) ps = 4096;
    uintptr_t pg = (uintptr_t)p & ~((uintptr_t)ps - 1);
    unsigned char vec;
    if (mincore((void*)pg, (size_t)ps, &vec) != 0) return;
    int k = 0, page_left = (int)(ps - ((uintptr_t)p - pg));
    for (; k < cap - 1 && k < page_left; k++)
    {
        unsigned char c = ((const unsigned char*)(uintptr_t)p)[k];
        if (!c) break;
        out[k] = c >= 32 && c < 127 ? (char)c : '?';
    }
    out[k] = 0;
}
static u64 core_sys;
// every 10 s: how many channels FMOD is mixing (shows sound is really playing)
static void* fmod_monitor(void* p)
{
    int (*playing)(u64, int*, int*) = dlsym(h_core, "FMOD5_System_GetChannelsPlaying");
    int (*cpu)(u64, float*) = NULL;
    for (;;)
    {
        sleep(10);
        int ch = -1, real = -1;
        if (core_sys && playing) playing(core_sys, &ch, &real);
        LOG("[fmod] channels playing %d (real %d)", ch, real);
    }
    return p;
}
static void real_handler(void* emu, void* data)
{
    real_t* r = data; u64* g = bx_emu_gpr(emu); uint8_t* X = bx_emu_xmm(emu);
    u64* sp = (u64*)g[4];
    static const int wreg[4] = { 1, 2, 8, 9 };
    u64 x[8] = {0}, v[8] = {0}, stk[16]; size_t ns = 0; int ni = 0, nf = 0;
    for (int i = 0; r->sig[i]; i++)
    {
        int fl = r->sig[i] == 'f' || r->sig[i] == 'd';
        u64 raw = i < 4 ? (fl ? *(u64*)(X + 16 * i) : g[wreg[i]]) : sp[1 + i];
        if (fl) { if (r->sig[i] == 'f') raw = (uint32_t)raw; if (nf < 8) v[nf++] = raw; else stk[ns++] = raw; continue; }
        if (r->sig[i] == 'c') raw = wrap_cb(raw);
        if (ni < 8) x[ni++] = raw; else stk[ns++] = raw;
    }
    if (!strcmp(r->name, "FMOD_Studio_System_LoadBankFile"))
    {
        LOG("[fmod] LoadBankFile %s -> %s", (char*)x[1], (char*)map_bank(x[1]));
        x[1] = map_bank(x[1]);
    }
    u64 ret[4] = {0};
    bx_ncall(r->fn, x, v, stk, ns, ret);
    int res = (int)ret[0];
    if (!core_sys && res == 0 && !strcmp(r->name, "FMOD_Studio_System_GetCoreSystem") && x[1])
    {
        core_sys = *(u64*)x[1];
        pthread_t t; pthread_create(&t, NULL, fmod_monitor, NULL); pthread_detach(t);
    }
    if (r->calls++ == 0 || trace_fmod || (res != 0 && r->calls < 20 && strstr(r->name, "IsValid") == NULL))
    {
        char str[48] = "";
        if (res != 0) safe_cstr(x[1], str, sizeof str);
        LOG("[fmod] %s(%llx, %llx, %llx) = %d %s", r->name, (unsigned long long)x[0], (unsigned long long)x[1], (unsigned long long)x[2], res, str);
    }
    g[0] = (uint32_t)ret[0];
}
static u64 real_proc(const char* name)
{
    const char* sig = bridge_pinvoke_sig("FMOD", name);
    void* fn = dlsym(h_studio, name); if (!fn) fn = dlsym(h_core, name);
    if (!fn || !sig) { LOG("[fmod] %s: %s, answering silently", name, fn ? "no signature" : "not in the library"); return 0; }
    real_t* r = calloc(1, sizeof *r); r->fn = fn; r->sig = sig; snprintf(r->name, sizeof r->name, "%s", name);
    return (u64)bx_bridge_cb(real_handler, r, r->name);
}

// ---- Steam: answers with what Steam told PortHub about the player's account ----
// steam_app is this game's app id once Steam has confirmed to PortHub that the account has it (SteamAnswer in tools/bridge). Without
// that, nothing is owned, and Steam isn't there: starting it fails, and games that can do without go on. Games that name their save folder
// after the player's SteamID ("steamid=") find Steam there with that account. It never says yes to another app or to DLC.
#define FAKE_STEAM 0x7f00f0e00000ull
static uint32_t steam_app;
unsigned loader_steam(void);
static void steam_handler(void* emu, void* data)
{
    stub_t* s = data; u64* g = bx_emu_gpr(emu); const char* n = s->name;
    if (!s->logged) { s->logged = 1; LOG("[steamstub] %s", n); }
    static char dummy[4096] __attribute__((aligned(16)));
    // on: there's something true to say, the player's own account or that it has this game. Only the second answers questions about owning it.
    const char* id = loader_cfg("steamid"); int own = steam_app != 0, on = own || id;
    u64 ret = 0;
    // SteamInternal_SteamAPI_Init (SDK 1.58+) returns ESteamAPIInitResult: 0 is OK, 2 is "no Steam client".
    if (!strcmp(n, "SteamInternal_SteamAPI_Init")) ret = on ? 0 : 2;
    // Yes makes the game close, to be started again through Steam: only for another app. Games that can't do without Steam ("needsSteam")
    // aren't started before it confirmed them.
    else if (!strcmp(n, "SteamAPI_RestartAppIfNecessary")) {
        uint32_t app = (uint32_t)arg(g, 0);   // 0: whichever app this is (Steamworks.NET's sample code)
        ret = own && app && app != steam_app;
        LOG("[steamstub] the game asks about app %u, Steam confirmed %u", (uint32_t)arg(g, 0), steam_app);
    }
    // The player's SteamID64 (PortHub writes it from the signed-in account): games name save folders after it.
    else if (strstr(n, "GetSteamID") && strstr(n, "User")) ret = id ? strtoull(id, NULL, 10) : 0;
    // Only games that ask for the SteamID get a live-looking Steam user. For the others the user and pipe handles stay 0,
    // so Steamworks.NET leaves Steam alone: with live handles TUNIC goes on to achievements and then spins forever.
    else if (!strcmp(n, "SteamAPI_GetHSteamUser") || !strcmp(n, "SteamAPI_GetHSteamPipe")) ret = id ? 1 : 0;
    else if (strstr(n, "BIsSubscribedApp")) ret = own && (uint32_t)arg(g, 1) == steam_app;
    else if (!strcmp(n, "SteamAPI_ISteamApps_BIsSubscribed")) ret = own;
    else if (!strcmp(n, "SteamAPI_Init") || !strcmp(n, "SteamAPI_InitSafe") || strstr(n, "IsSteamRunning") ||
        strstr(n, "RequestCurrentStats") || strstr(n, "BLoggedOn")) ret = on;
    else if (!strncmp(n, "SteamAPI_Steam", 14) || !strncmp(n, "SteamInternal_", 14) || !strcmp(n, "SteamClient") || (strstr(n, "_GetISteam") && id)) ret = on ? (u64)dummy : 0;
    else if (strstr(n, "Language")) ret = (u64)"english";
    else if (strstr(n, "PersonaName")) ret = (u64)"Player";
    else if (strstr(n, "Name")) ret = (u64)"";
    g[0] = ret;
}

// ---- DualSense: the Windows-only native library is absent; answer "no controllers" so the game doesn't throw
// (DualSenseUnity.NativeMethods is called every frame; each missing-DLL exception was logged and cost CPU) ----
#define FAKE_DS 0x7f00f0d10000ull
static void ds_handler(void* emu, void* data)
{
    stub_t* s = data; u64* g = bx_emu_gpr(emu); const char* n = s->name;
    if (!s->logged) { s->logged = 1; LOG("[dsstub] %s", n); }
    u64 ret = 0;
    // ControllerInputState (0xE8 bytes) comes back through the hidden return pointer in the first argument (x64 ABI).
    if (!strcmp(n, "GetControllerInputState"))
    {
        u64 p = g[1];
        if (p) { memset((void*)p, 0, 0xE8); ret = p; }
    }
    g[0] = ret;
}

static u64 dll_hook(const char* name)
{
    if (!strncasecmp(name, "steam_api", 9)) { LOG("[steamstub] LoadLibrary(%s) -> %s", name, steam_app ? "Steam confirmed this game" : loader_cfg("steamid") ? "the player's account" : "no Steam"); return FAKE_STEAM; }
    if (!strncasecmp(name, "DualSenseWindowsNative", 22)) { LOG("[dsstub] LoadLibrary(%s) -> no controllers", name); return FAKE_DS; }
    if (strncasecmp(name, "fmod", 4)) return 0;
    LOG("[fmodstub] LoadLibrary(%s) -> %s", name, h_studio ? "FMOD for arm64" : "silent FMOD");
    return FAKE_MOD;
}
static u64 proc_hook(u64 mod, const char* name)
{
    if (mod == FAKE_STEAM)
    {
        stub_t* s = calloc(1, sizeof *s); snprintf(s->name, sizeof s->name, "%s", name);
        return (u64)bx_bridge_cb(steam_handler, s, s->name);
    }
    if (mod == FAKE_DS)
    {
        stub_t* s = calloc(1, sizeof *s); snprintf(s->name, sizeof s->name, "%s", name);
        return (u64)bx_bridge_cb(ds_handler, s, s->name);
    }
    if (mod != FAKE_MOD) return 0;
    if (h_studio) { u64 p = real_proc(name); if (p) return p; }
    stub_t* s = calloc(1, sizeof *s); snprintf(s->name, sizeof s->name, "%s", name);
    for (const rule_t* r = rules; r->name; r++) if (!strcmp(r->name, name)) { s->r = r; break; }
    return (u64)bx_bridge_cb(handler, s, s->name);
}
void plugins_install(void)
{
    const char* v = loader_cfg("fmodVersion"); if (v) fmod_version = (unsigned)strtoul(v, NULL, 0);
    const char* b = loader_cfg("banks"); const char* root = loader_root();
    if (b) snprintf(bank_dir, sizeof bank_dir, "%s/", b);
    else snprintf(bank_dir, sizeof bank_dir, "%s/%s/StreamingAssets/", root, loader_cfg("data") ? loader_cfg("data") : "Game_Data");
    steam_app = loader_steam();
    shim_dll_hook = dll_hook; shim_proc_hook = proc_hook;
    // RunnerActivity loads them (by full path) before Unity starts; RTLD_NOLOAD finds them by soname.
    h_core = dlopen("libfmod.so", RTLD_NOW | RTLD_NOLOAD);
    h_studio = dlopen("libfmodstudio.so", RTLD_NOW | RTLD_NOLOAD);
    if (!h_studio || !h_core) h_core = h_studio = NULL;
    trace_fmod = loader_trace("fmod", NULL, 0);
    LOG("[fmod] arm64 FMOD %s", h_studio ? "found: the game's FMOD calls go to it" : "not loaded: silent FMOD");
}
