// libil2cpp.so for Unity's 64-bit Android player, backed by Mono instead of compiled game code: the engine looks up
// the il2cpp_* API here and gets Mono's functions. Most are the same function under another name (forward.S, made by
// gen.py); the ones that differ are written out below.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <unistd.h>
#include <dirent.h>
#include <sys/mman.h>
#include <dlfcn.h>
#include <pthread.h>
#include <android/log.h>
#define EXPORT __attribute__((visibility("default")))
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "porthub-mono64", __VA_ARGS__)
typedef void* P; typedef const char* S;

extern P mono_domain_get(void), mono_get_root_domain(void), mono_jit_init_version(S, S), mono_get_corlib(void);
extern P mono_array_new(P, P, uintptr_t), mono_array_new_full(P, P, uintptr_t*, intptr_t*), mono_array_new_specific(P, uintptr_t);
extern P mono_object_new(P, P), mono_value_box(P, P, P), mono_object_unbox(P), mono_object_get_class(P);
extern P mono_string_new(P, S), mono_string_new_len(P, S, unsigned), mono_string_new_utf16(P, const uint16_t*, int32_t);
extern P mono_class_vtable(P, P), mono_vtable_get_static_field_data(P), mono_class_from_mono_type(P), mono_class_get_type(P);
extern P mono_class_get(P, uint32_t), mono_class_get_image(P), mono_class_get_nesting_type(P), mono_class_get_element_class(P);
extern P mono_class_get_method_from_name(P, S, int), mono_class_get_property_from_name(P, S), mono_property_get_get_method(P);
extern P mono_class_get_fields(P, P*), mono_field_get_type(P), mono_field_get_parent(P), mono_field_get_value_object(P, P, P);
extern int mono_class_is_subclass_of(P, P, int), mono_class_is_valuetype(P), mono_class_get_rank(P);
extern void mono_runtime_class_init(P), mono_field_static_get_value(P, P, P), mono_field_static_set_value(P, P, P), mono_field_set_value(P, P, P);
extern uint32_t mono_field_get_flags(P), mono_method_get_flags(P, uint32_t*), mono_signature_get_param_count(P);
extern S mono_image_get_name(P); extern int mono_image_get_table_rows(P, int);
extern P mono_custom_attrs_from_class(P), mono_custom_attrs_from_method(P), mono_custom_attrs_from_field(P, P);
extern int mono_custom_attrs_has_attr(P, P), mono_metadata_type_equal(P, P), mono_type_get_type(P); extern void mono_custom_attrs_free(P);
extern P mono_method_signature(P), mono_signature_get_params(P, P*), mono_signature_get_return_type(P), mono_method_get_class(P);
extern void mono_method_get_param_names(P, S*); extern P mono_method_get_object(P, P, P), mono_type_get_object(P, P), mono_reflection_type_get_type(P);
extern P mono_runtime_invoke(P, P, P*, P*), mono_object_to_string(P, P*); extern char* mono_string_to_utf8(P); extern void mono_free(P);
extern void mono_add_internal_call(S, const void*), mono_set_dirs(S, S), mono_set_assemblies_path(S), mono_config_parse_memory(S), mono_set_signal_chaining(int);
extern int mono_runtime_set_main_args(int, char**); extern P mono_domain_assembly_open(P, S); extern void mono_assembly_foreach(void (*)(P, P), P);
extern P mono_gc_alloc_fixed(size_t, P, int, P, S) __attribute__((weak));
extern void mono_gc_free_fixed(P) __attribute__((weak));
extern char* mono_type_get_name_full(P, int);
extern void mono_unity_gc_heap_foreach(P, P) __attribute__((weak)), mono_unity_gc_handles_foreach_get_target(P, P) __attribute__((weak)), mono_trace_set_level_string(S), mono_trace_set_mask_string(S);
extern void mono_dl_fallback_register(void*, void*, void*, void*) __attribute__((weak));
extern void mono_set_config_dir(S) __attribute__((weak));
extern void mono_config_parse(S) __attribute__((weak));
extern void mono_dllmap_insert(P, S, S, S, S) __attribute__((weak));
extern void mono_config_parse_memory(S);
extern void mono_gc_register_root(P, size_t, P, int, P, S) __attribute__((weak));
extern void mono_gc_deregister_root(P) __attribute__((weak));
extern void mono_unity_stop_gc_world(void) __attribute__((weak)), mono_unity_start_gc_world(void) __attribute__((weak));

static P dom(void) { P d = mono_domain_get(); return d ? d : mono_get_root_domain(); }

// ---------------- internal calls ----------------
typedef struct ic { struct ic* next; char* name; const void* fn; } ic_t;
static ic_t* ics[4096]; static pthread_mutex_t ic_lock = PTHREAD_MUTEX_INITIALIZER;
static int up, n_early;   // Mono drops calls registered before it starts, which is when the engine registers most: kept, then handed over
static unsigned hash(S s) { unsigned h = 5381; while (*s) h = h * 33 + (unsigned char)*s++; return h & 4095; }
EXPORT void il2cpp_add_internal_call(S name, const void* fn)
{
    ic_t* i = malloc(sizeof *i); i->name = strdup(name); i->fn = fn; unsigned h = hash(name);
    pthread_mutex_lock(&ic_lock); i->next = ics[h]; ics[h] = i; pthread_mutex_unlock(&ic_lock);
    if (up) mono_add_internal_call(name, fn); else n_early++;
}
EXPORT const void* il2cpp_resolve_icall(S name) { for (ic_t* i = ics[hash(name)]; i; i = i->next) if (!strcmp(i->name, name)) return i->fn; return NULL; }

// ---------------- native library loading (FMOD shim for the 2017 games) ----------------
static char bridge_libdir[512];
static void* fmod_handle;
static void* (*fmod_resolve)(S);
static int is_fmod_name(S name)
{
    if (!name) return 0;
    S b = strrchr(name, '/'); b = b ? b + 1 : name;
    return !strcmp(b, "fmod") || !strcmp(b, "fmodstudio") || !strcmp(b, "libfmod.so") || !strcmp(b, "libfmodstudio.so")
        || !strncmp(b, "libfmod.so.", 11) || !strncmp(b, "libfmodstudio.so.", 17);
}
static void* ph_load(S name, int flags, char** err, void* ud)
{
    (void)flags; (void)err; (void)ud;
    if (!name || !*name) return NULL;
    const int mode = RTLD_NOW | RTLD_LOCAL;
    if (!strcmp(name, "__Internal")) name = "libunity.so";
    if (is_fmod_name(name) && bridge_libdir[0])
    {
        char fp[900]; snprintf(fp, sizeof fp, "%s/libfmodshim.so", bridge_libdir);
        void* h = dlopen(fp, mode);
        if (h) { fmod_handle = h; fmod_resolve = (void* (*)(S))dlsym(h, "porthub_fmod_resolve"); return h; }
    }
    void* h = dlopen(name, mode);
    if (h) return h;
    if (!strchr(name, '/') && bridge_libdir[0])
    {
        char p[900];
        if (!strncmp(name, "lib", 3)) { if (strstr(name, ".so")) snprintf(p, sizeof p, "%s/%s", bridge_libdir, name); else snprintf(p, sizeof p, "%s/%s.so", bridge_libdir, name); }
        else { if (strstr(name, ".so")) snprintf(p, sizeof p, "%s/lib%s", bridge_libdir, name); else snprintf(p, sizeof p, "%s/lib%s.so", bridge_libdir, name); }
        h = dlopen(p, mode);
        if (h) return h;
    }
    return NULL;
}
static void* ph_sym(void* h, S name, char** err, void* ud)
{
    (void)err; (void)ud;
    if (fmod_resolve && h == fmod_handle && name) { void* p = fmod_resolve(name); if (p) return p; }
    return h ? dlsym(h, name) : NULL;
}
static void ph_unload(void* h, void* ud) { (void)h; (void)ud; }

// ---------------- start-up ----------------
static char managed[600];   // the APK's Managed folder: the engine unpacks it to storage and says where before it starts the runtime
extern void mono_unity_set_data_dir(S);
EXPORT void il2cpp_set_data_dir(S dir)
{
    // Games built by buildMono64 keep their assemblies in shared storage: UA_MONO64_MANAGED says where.
    S e = getenv("UA_MONO64_MANAGED"); if (!e || !*e) e = getenv("PORTHUB_MONO_MANAGED");
    snprintf(managed, sizeof managed, "%s", (e && *e) ? e : (dir ? dir : ""));
    mono_unity_set_data_dir(dir);
}
static void log_mono(S domain, S level, S msg, int fatal, P user) { (void)user; LOG("mono %s %s: %s%s", domain ? domain : "", level, msg, fatal ? " (fatal)" : ""); }
EXPORT int il2cpp_init(S name)
{
    LOG("starting Mono for %s with %s", name ? name : "?", managed);
    Dl_info di; char lib[512] = "", etc[640], cfg[1400];
    if (dladdr((void*)il2cpp_init, &di) && di.dli_fname) { snprintf(lib, sizeof lib, "%s", di.dli_fname); char* s = strrchr(lib, '/'); if (s) *s = 0; }
    snprintf(bridge_libdir, sizeof bridge_libdir, "%s", lib);
    // P/Invokes into the game's native libraries go through here: FMOD is replaced by PortHub's shim.
    if (mono_dl_fallback_register) mono_dl_fallback_register((void*)ph_load, (void*)ph_sym, (void*)ph_unload, NULL);
    snprintf(etc, sizeof etc, "%s/etc", managed);
    extern void mono_trace_set_log_handler(P, P); mono_trace_set_log_handler((P)log_mono, NULL);
    S tr = getenv("PORTHUB_MONO_TRACE"); if (tr) { mono_trace_set_level_string("debug"); mono_trace_set_mask_string(tr); }
    mono_set_dirs(managed, etc); mono_set_assemblies_path(managed); mono_set_signal_chaining(1);
    char etcCfg[900]; snprintf(etcCfg, sizeof etcCfg, "%s/mono/config", etc);
    if (access(etcCfg, R_OK) == 0)
    {
        // The game's own config (the 2017 games ship etc/mono/config with their dllmaps).
        if (mono_set_config_dir) mono_set_config_dir(etc);
        if (mono_config_parse) mono_config_parse(NULL);
        if (mono_dllmap_insert)
        {
            static const char* const helpers[][2] = {
                { "MonoPosixHelper", "libMonoPosixHelper.so" }, { "System.Native", "libmono-native.so" },
                { "System.Net.Security.Native", "libmono-native.so" }, { "System.Globalization.Native", "libmono-native.so" },
            };
            for (size_t i = 0; i < sizeof helpers / sizeof helpers[0]; i++)
            {
                char p[900]; snprintf(p, sizeof p, "%s/%s", lib, helpers[i][1]);
                if (access(p, R_OK) == 0) mono_dllmap_insert(NULL, helpers[i][0], NULL, p, NULL);
            }
        }
    }
    else
    {
        snprintf(cfg, sizeof cfg, "<configuration><dllmap dll=\"System.Native\" target=\"%s/libmono-native.so\"/>"
            "<dllmap dll=\"MonoPosixHelper\" target=\"%s/libMonoPosixHelper.so\"/><dllmap dll=\"libc\" target=\"libc.so\"/></configuration>", lib, lib);
        mono_config_parse_memory(cfg);
    }
    P d = mono_jit_init_version("Unity Root Domain", "v4.0.30319");
    if (!d) { LOG("mono_jit_init_version failed"); return 0; }
    // System.Configuration throws when the app has no config file name; the file itself needn't exist.
    extern void mono_domain_set_config(P, S, S);
    char config[640]; snprintf(config, sizeof config, "%s/app.config", managed); mono_domain_set_config(d, managed, config);
    up = 1; for (int h = 0; h < 4096; h++) for (ic_t* i = ics[h]; i; i = i->next) mono_add_internal_call(i->name, i->fn);
    // The engine expects every assembly to be there already.
    DIR* dir = opendir(managed); struct dirent* e; int n = 0, bad = 0;
    while (dir && (e = readdir(dir)))
    {
        size_t l = strlen(e->d_name); if (l < 5 || strcmp(e->d_name + l - 4, ".dll")) continue;
        char p[900]; snprintf(p, sizeof p, "%s/%s", managed, e->d_name);
        if (mono_domain_assembly_open(d, p)) n++; else { bad++; LOG("could not open %s", e->d_name); }
    }
    if (dir) closedir(dir);
    LOG("Mono is up: %d assemblies, %d failed, %d engine calls", n, bad, n_early);
    return 1;
}
EXPORT int il2cpp_init_utf16(const uint16_t* n) { (void)n; return il2cpp_init("utf16"); }
EXPORT void il2cpp_shutdown(void) { LOG("shutdown"); }
EXPORT void il2cpp_set_commandline_arguments(int c, char** v, S b) { (void)b; if (c > 0) mono_runtime_set_main_args(c, v); }

// ---------------- the same call with Mono's extra domain or vtable argument ----------------
EXPORT P il2cpp_array_new(P k, uintptr_t n) { return mono_array_new(dom(), k, n); }
EXPORT P il2cpp_array_new_specific(P k, uintptr_t n) { return mono_array_new_specific(mono_class_vtable(dom(), k), n); }
EXPORT P il2cpp_array_new_full(P k, uintptr_t* l, intptr_t* b) { return mono_array_new_full(dom(), k, l, b); }
extern uintptr_t mono_array_length(P); extern int32_t mono_array_element_size(P);
EXPORT uint32_t il2cpp_array_get_byte_length(P a) { return (uint32_t)(mono_array_length(a) * mono_array_element_size(mono_object_get_class(a))); }
EXPORT P il2cpp_object_new(P k) { return mono_object_new(dom(), k); }
EXPORT P il2cpp_value_box(P k, P v) { return mono_value_box(dom(), k, v); }
EXPORT P il2cpp_string_new(S s) { return mono_string_new(dom(), s); }
EXPORT P il2cpp_string_new_len(S s, uint32_t n) { return mono_string_new_len(dom(), s, n); }
EXPORT P il2cpp_string_new_utf16(const uint16_t* s, int32_t n) { return mono_string_new_utf16(dom(), s, n); }
EXPORT P il2cpp_field_get_value_object(P f, P o) { return mono_field_get_value_object(dom(), f, o); }
EXPORT void il2cpp_field_static_get_value(P f, P v) { mono_field_static_get_value(mono_class_vtable(dom(), mono_field_get_parent(f)), f, v); }
EXPORT void il2cpp_field_static_set_value(P f, P v) { mono_field_static_set_value(mono_class_vtable(dom(), mono_field_get_parent(f)), f, v); }
EXPORT void il2cpp_runtime_class_init(P k) { mono_runtime_class_init(mono_class_vtable(dom(), k)); }
EXPORT P il2cpp_class_get_static_field_data(P k) { return mono_vtable_get_static_field_data(mono_class_vtable(dom(), k)); }
EXPORT P il2cpp_method_get_object(P m, P k) { return mono_method_get_object(dom(), m, k); }
EXPORT P il2cpp_type_get_object(P t) { return mono_type_get_object(dom(), t); }

// ---------------- assemblies and images ----------------
typedef struct { P* v; size_t n, cap; } list_t;
static void add_asm(P a, P l_) { list_t* l = l_; if (l->n == l->cap) l->v = realloc(l->v, (l->cap += 128) * sizeof(P)); l->v[l->n++] = a; }
EXPORT P* il2cpp_domain_get_assemblies(P d, size_t* n)
{
    (void)d; static list_t kept; list_t l = {0}; mono_assembly_foreach(add_asm, &l);
    if (l.n != kept.n) kept = l; else free(l.v);     // the caller never frees the list
    *n = kept.n; return kept.v;
}
EXPORT P il2cpp_domain_assembly_open(P d, S name)
{
    char p[900]; size_t l = strlen(name);
    snprintf(p, sizeof p, "%s/%s%s", managed, name, l > 4 && !strcmp(name + l - 4, ".dll") ? "" : ".dll");
    P a = access(p, R_OK) ? NULL : mono_domain_assembly_open(d ? d : dom(), p);
    if (!a) LOG("assembly %s isn't there", name);
    return a;
}
EXPORT size_t il2cpp_image_get_class_count(P im) { return (size_t)mono_image_get_table_rows(im, 2); }
EXPORT P il2cpp_image_get_class(P im, size_t i) { return mono_class_get(im, 0x02000001u + (uint32_t)i); }

// ---------------- classes, fields, types ----------------
EXPORT P il2cpp_class_from_type(P t) { return mono_class_from_mono_type(t); }
EXPORT P il2cpp_class_from_il2cpp_type(P t) { return mono_class_from_mono_type(t); }
EXPORT P il2cpp_class_from_system_type(P t) { return mono_class_from_mono_type(mono_reflection_type_get_type(t)); }
EXPORT S il2cpp_class_get_assemblyname(P k) { return mono_image_get_name(mono_class_get_image(k)); }
EXPORT P il2cpp_class_get_declaring_type(P k) { return mono_class_get_nesting_type(k); }
EXPORT int il2cpp_class_has_parent(P k, P p) { return mono_class_is_subclass_of(k, p, 0); }
EXPORT int il2cpp_class_has_references(P k)
{
    P it = NULL, f; while ((f = mono_class_get_fields(k, &it)))
    {
        if (mono_field_get_flags(f) & 0x10) continue;
        P fk = mono_class_from_mono_type(mono_field_get_type(f));
        if (!mono_class_is_valuetype(fk)) return 1;
        if (fk != k && il2cpp_class_has_references(fk)) return 1;
    }
    return 0;
}
static int has(P ca, P attr) { if (!ca) return 0; int r = mono_custom_attrs_has_attr(ca, attr) != 0; mono_custom_attrs_free(ca); return r; }
EXPORT int il2cpp_class_has_attribute(P k, P a) { return has(mono_custom_attrs_from_class(k), a); }
EXPORT int il2cpp_method_has_attribute(P m, P a) { return has(mono_custom_attrs_from_method(m), a); }
EXPORT int il2cpp_field_has_attribute(P f, P a) { return has(mono_custom_attrs_from_field(mono_field_get_parent(f), f), a); }
// 2022.3
EXPORT P il2cpp_custom_attrs_from_field(P f) { return mono_custom_attrs_from_field(mono_field_get_parent(f), f); }
EXPORT int il2cpp_field_is_literal(P f) { return (mono_field_get_flags(f) & 0x40) != 0; }
EXPORT void il2cpp_field_set_value_object(P o, P f, P v)
{ mono_field_set_value(o, f, v && mono_class_is_valuetype(mono_class_from_mono_type(mono_field_get_type(f))) ? mono_object_unbox(v) : v); }
EXPORT int il2cpp_type_equals(P a, P b) { return mono_metadata_type_equal(a, b); }
EXPORT char* il2cpp_type_get_assembly_qualified_name(P t) { return mono_type_get_name_full(t, 3); }
EXPORT char* il2cpp_type_get_reflection_name(P t) { return mono_type_get_name_full(t, 1); }   // 2022.3
EXPORT P il2cpp_type_get_class_or_element_class(P t)
{ int k = mono_type_get_type(t); P c = mono_class_from_mono_type(t); return k == 0x0f || k == 0x14 || k == 0x1d ? mono_class_get_element_class(c) : c; }
EXPORT void il2cpp_type_get_name_chunked(P t, void (*f)(P, P), P u) { char* s = mono_type_get_name_full(t, 0); f(s, u); mono_free(s); }

// ---------------- methods ----------------
EXPORT P il2cpp_method_get_declaring_type(P m) { return mono_method_get_class(m); }
EXPORT P il2cpp_method_get_from_reflection(P o) { return o ? ((P*)o)[2] : NULL; }
EXPORT uint32_t il2cpp_method_get_param_count(P m) { return mono_signature_get_param_count(mono_method_signature(m)); }
EXPORT P il2cpp_method_get_param(P m, uint32_t i)
{ P s = mono_method_signature(m), it = NULL, t; for (;; i--) { t = mono_signature_get_params(s, &it); if (!t || !i) return t; } }
EXPORT S il2cpp_method_get_param_name(P m, uint32_t i)
{ uint32_t n = il2cpp_method_get_param_count(m); if (i >= n) return NULL; S v[n]; memset(v, 0, sizeof v); mono_method_get_param_names(m, v); return v[i]; }
EXPORT P il2cpp_method_get_return_type(P m) { return mono_signature_get_return_type(mono_method_signature(m)); }
EXPORT int il2cpp_method_is_instance(P m) { return !(mono_method_get_flags(m, NULL) & 0x10); }

// ---------------- running code, exceptions ----------------
EXPORT P il2cpp_runtime_invoke_convert_args(P m, P o, P* a, int n, P* exc)
{
    P v[n + 1];
    for (int i = 0; i < n; i++) v[i] = a[i] && mono_class_is_valuetype(mono_class_from_mono_type(il2cpp_method_get_param(m, i))) ? mono_object_unbox(a[i]) : a[i];
    return mono_runtime_invoke(m, o, v, exc);
}
EXPORT void il2cpp_runtime_object_init_exception(P o, P* exc)
{ P k = mono_object_get_class(o), m = mono_class_get_method_from_name(k, ".ctor", 0); if (m) mono_runtime_invoke(m, mono_class_is_valuetype(k) ? mono_object_unbox(o) : o, NULL, exc); }
static void put(P str, char* out, int n) { if (n < 1) return; out[0] = 0; if (!str) return; char* u = mono_string_to_utf8(str); if (u) { snprintf(out, n, "%s", u); mono_free(u); } }
EXPORT void il2cpp_format_exception(P e, char* out, int n) { P x = NULL, s = mono_object_to_string(e, &x); put(x ? NULL : s, out, n); }
EXPORT void il2cpp_format_stack_trace(P e, char* out, int n)
{ P x = NULL, p = mono_class_get_property_from_name(mono_object_get_class(e), "StackTrace"); put(p ? mono_runtime_invoke(mono_property_get_get_method(p), e, NULL, &x) : NULL, out, n); }
EXPORT void il2cpp_native_stack_trace(P e, P* a, int* n, char** u, char** i) { (void)e; if (a) *a = NULL; if (n) *n = 0; if (u) *u = NULL; if (i) *i = NULL; }

// ---------------- memory ----------------
// The 2017 runtime has no mono_gc_alloc_fixed: fall back to a plain rooted allocation, as the 2017 bridge did.
EXPORT P il2cpp_gc_alloc_fixed(size_t n)
{
    if (mono_gc_alloc_fixed) return mono_gc_alloc_fixed(n, NULL, 3, NULL, "engine");
    P p = calloc(1, n ? n : 1);
    if (p && mono_gc_register_root) mono_gc_register_root(p, n, NULL, 0, NULL, "unity");
    return p;
}
EXPORT void il2cpp_gc_free_fixed(P p)
{
    if (!p) return;
    if (mono_gc_alloc_fixed && mono_gc_free_fixed) { mono_gc_free_fixed(p); return; }
    if (mono_gc_deregister_root) mono_gc_deregister_root(p);
    free(p);
}
EXPORT void il2cpp_gc_foreach_heap(P f, P u) { if (mono_unity_gc_heap_foreach) mono_unity_gc_heap_foreach(f, u); }
EXPORT void il2cpp_gchandle_foreach_get_target(P f, P u) { if (mono_unity_gc_handles_foreach_get_target) mono_unity_gc_handles_foreach_get_target(f, u); }
EXPORT void il2cpp_stop_gc_world(void) { if (mono_unity_stop_gc_world) mono_unity_stop_gc_world(); }
EXPORT void il2cpp_start_gc_world(void) { if (mono_unity_start_gc_world) mono_unity_start_gc_world(); }

// Unity 2019.4 reads AttributeUsageAttribute's m_allowMultiple and m_inherited. Newer class libraries call them
// _allowMultiple and _inherited.
extern P mono_class_get_field_from_name(P, S);
EXPORT P il2cpp_class_get_field_from_name(P klass, S name)
{ P f = mono_class_get_field_from_name(klass, name); return f || !name || name[0] != 'm' || name[1] != '_' ? f : mono_class_get_field_from_name(klass, name + 1); }

// Unity 2019.4 asks for the search for unused objects in two calls. All threads stand still in between, maybe inside
// malloc, so its lists get their memory straight from the kernel.
extern P mono_unity_liveness_allocate_struct(P, unsigned, P, P, P) __attribute__((weak)); extern void mono_unity_liveness_finalize(P) __attribute__((weak)), mono_unity_liveness_free_struct(P) __attribute__((weak));
extern P mono_unity_liveness_calculation_begin(P, unsigned, P, P, void (*)(void), void (*)(void)) __attribute__((weak));
extern void mono_unity_liveness_calculation_end(P) __attribute__((weak));
static P live_blocks(P p, size_t n, P u)
{
    (void)u; if (p && !n) { munmap(p, 8 * 1024); return NULL; }     // k_block_size in Mono's unity-liveness.c
    P r = mmap(NULL, n, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0); return r == MAP_FAILED ? NULL : r;
}
static void (*live_started)(void);
static int live_via_begin;
EXPORT P il2cpp_unity_liveness_calculation_begin(P filter, int max, P cb, P user, void (*started)(void), void (*stopped)(void))
{
    // The 2017 runtime's own begin/end stop the world themselves (it has no mono_unity_stop_gc_world to do it here).
    if (mono_unity_liveness_calculation_begin) { live_via_begin = 1; return mono_unity_liveness_calculation_begin(filter, (unsigned)max, cb, user, started, stopped); }
    live_via_begin = 0;
    if (!mono_unity_liveness_allocate_struct) return NULL;
    P s = mono_unity_liveness_allocate_struct(filter, (unsigned)max, cb, user, (P)live_blocks); live_started = started; if (stopped) stopped(); if (mono_unity_stop_gc_world) mono_unity_stop_gc_world(); return s;
}
EXPORT void il2cpp_unity_liveness_calculation_end(P s)
{
    if (!s) return;
    if (live_via_begin) { if (mono_unity_liveness_calculation_end) mono_unity_liveness_calculation_end(s); return; }
    if (mono_unity_liveness_finalize) mono_unity_liveness_finalize(s); if (mono_unity_start_gc_world) mono_unity_start_gc_world(); if (live_started) live_started(); if (mono_unity_liveness_free_struct) mono_unity_liveness_free_struct(s);
}

// ---------------- not needed to play: debugger, profiler, settings of the other runtime ----------------
#define NONE(n) EXPORT uint64_t il2cpp_##n(void) { return 0; }
NONE(class_get_bitmap) NONE(class_get_bitmap_size) NONE(debug_get_method_info) NONE(debugger_set_agent_options) NONE(register_debugger_agent_transport)
NONE(gc_has_strict_wbarriers) NONE(gc_set_external_allocation_tracker) NONE(gc_set_external_wbarrier_tracker) NONE(is_vm_thread)
NONE(override_stack_backtrace) NONE(register_log_callback) NONE(set_commandline_arguments_utf16) NONE(set_config) NONE(set_config_dir) NONE(set_config_utf16)
NONE(set_default_thread_affinity) NONE(set_memory_callbacks) NONE(set_temp_dir) NONE(stats_dump_to_file) NONE(stats_get_value)
NONE(monitor_pulse) NONE(monitor_pulse_all) NONE(monitor_try_wait) NONE(monitor_wait)
NONE(current_thread_get_frame_at) NONE(current_thread_get_stack_depth) NONE(current_thread_get_top_frame) NONE(current_thread_walk_frame_stack)
NONE(thread_get_name) NONE(thread_get_frame_at) NONE(thread_get_stack_depth) NONE(thread_get_top_frame) NONE(thread_walk_frame_stack)
// Mono stops the process when a thread it doesn't know asks; IL2CPP answers NULL.
extern P mono_thread_current(void);
EXPORT P il2cpp_thread_current(void) { return mono_domain_get() ? mono_thread_current() : NULL; }
EXPORT P il2cpp_thread_get_all_attached_threads(size_t* n) { *n = 0; return NULL; }

// The 2017 player's calls that the newer API list does not have (from the 2017 bridge).
EXPORT P il2cpp_field_get_object(P f, P refclass) { return mono_field_get_value_object(dom(), refclass ? refclass : mono_field_get_parent(f), f); }
EXPORT P il2cpp_field_get_from_reflection(P rf) { return rf ? *(P*)((char*)rf + 24) : NULL; }   // MonoReflectionField { object, klass, field }
EXPORT void il2cpp_debug_foreach_method(P fn, P ud) { (void)fn; (void)ud; }
EXPORT size_t il2cpp_memory_pool_get_region_size(void) { return 0; }
EXPORT void il2cpp_memory_pool_set_region_size(size_t s) { (void)s; }
EXPORT void il2cpp_profiler_install(P a, P b) { (void)a; (void)b; }
EXPORT void il2cpp_profiler_set_events(int e) { (void)e; }
EXPORT void il2cpp_profiler_install_enter_leave(P a, P b) { (void)a; (void)b; }
EXPORT void il2cpp_profiler_install_allocation(P a) { (void)a; }
EXPORT void il2cpp_profiler_install_gc(P a, P b) { (void)a; (void)b; }
EXPORT void il2cpp_profiler_install_fileio(P a) { (void)a; }
EXPORT void il2cpp_profiler_install_thread(P a, P b) { (void)a; (void)b; }
