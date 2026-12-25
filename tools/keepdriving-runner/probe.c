// Keep Driving probe: starts Box64 inside the Android app process, loads the
// Windows x64 GameMaker executable (YYC build) and enters its entry point.
#define _GNU_SOURCE
#include "shim.h"
#include "wsi.h"
#include <unistd.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>
#include <errno.h>
#include <sched.h>
#include <sys/stat.h>

extern bx_import_t hades_crt[], hades_math[], hades_platform[], hades_jump[];
extern bx_import_t hades_extra[], hades_kernel[], hades_display[], hades_stdio[];
extern bx_import_t kd_imports[];
extern bx_import_t kd_crt_table[];

// embed.c (shared with PortHub's IL2CPP loader) asks for IL2CPP loader options; Keep Driving has no il2cpp.properties.
const char* loader_cfg(const char* key)
{
    (void)key;
    return NULL;
}

void shim_note_image(uint8_t *, size_t);
void kd_set_image(uint8_t *, size_t);
int kd_probe(int argc, char **argv);

// Optional tuning file in the game directory (kd_config.txt): VAR=value lines
// override Box64 environment variables, "affinity=4-8" confines this worker and
// every thread it spawns to those CPUs.
static void kd_read_config(void)
{
    FILE *f = fopen("kd_config.txt", "r");
    if (!f) return;
    char line[256];
    while (fgets(line, sizeof line, f)) {
        char *s = line;
        while (*s && isspace((unsigned char)*s)) ++s;
        char *e = s + strlen(s);
        while (e > s && isspace((unsigned char)e[-1])) *--e = 0;
        if (!*s || *s == '#') continue;
        char *eq = strchr(s, '=');
        if (!eq) continue;
        *eq = 0;
        char *k = s, *v = eq + 1;
        char *ke = eq;
        while (ke > k && isspace((unsigned char)ke[-1])) *--ke = 0;
        while (*v && isspace((unsigned char)*v)) ++v;
        if (!strcasecmp(k, "affinity")) {
            cpu_set_t set; CPU_ZERO(&set);
            char *p = v;
            while (*p) {
                char *end; long a = strtol(p, &end, 10);
                if (end == p) { ++p; continue; }
                long b = a;
                if (*end == '-') { b = strtol(end + 1, &end, 10); }
                for (long c = a; c <= b && c < CPU_SETSIZE; ++c) if (c >= 0) CPU_SET((int)c, &set);
                p = (*end == ',') ? end + 1 : end;
            }
            int r = sched_setaffinity(0, sizeof set, &set);
            fprintf(stderr, "[kd] affinity '%s' -> %s\n", v, r ? strerror(errno) : "ok");
        } else if (k[0]) {
            setenv(k, v, 1);
            fprintf(stderr, "[kd] config %s=%s\n", k, v);
        }
    }
    fclose(f);
}

void *__real_bx_import_bridge(bx_import_t *);
void *__wrap_bx_import_bridge(bx_import_t *im)
{
    return __real_bx_import_bridge(im);
}

bx_import_t *__wrap_shim_lookup(const char *dll, const char *name)
{
    bx_import_t *tables[] = {
        kd_imports,
        kd_crt_table,
        hades_stdio, hades_display, hades_extra, hades_kernel, hades_jump,
        hades_crt, hades_math, hades_platform, shim_seh_table, shim_core_table,
        shim_misc_table, shim_extra_table
    };
    for (size_t i = 0; i < sizeof tables / sizeof tables[0]; ++i)
        for (bx_import_t *p = tables[i]; p->name; ++p)
            if (!strcasecmp(dll, p->dll) && !strcmp(name, p->name)) return p;
    // UCRT aliases the same entry points from several api-ms-win-crt DLLs and
    // VCRUNTIME140 (setjmp/longjmp/memcpy...). Match by name as a fallback.
    if (strcasestr(dll, "api-ms-win-crt") || strcasestr(dll, "vcruntime")) {
        for (size_t i = 0; i < sizeof tables / sizeof tables[0]; ++i)
            for (bx_import_t *p = tables[i]; p->name; ++p)
                if (!strcmp(name, p->name)) return p;
    }
    bx_import_t *im = calloc(1, sizeof *im);
    if (!im) abort();
    im->dll = strdup(dll);
    im->name = strdup(name);
    return im;
}

static void kd_prepare_profile_dirs(const char *root)
{
    // DXVK creates AppData\Local\dxvk with a single CreateDirectoryW call; the
    // parent profile folders must exist first.
    static const char *parts[] = {
        "Users", "Users/Player", "Users/Player/AppData", "Users/Player/AppData/Local"
    };
    char path[PATH_MAX];
    for (size_t i = 0; i < sizeof parts / sizeof parts[0]; ++i) {
        snprintf(path, sizeof path, "%s/%s", root, parts[i]);
        if (mkdir(path, 0755) && errno != EEXIST)
            fprintf(stderr, "[kd] cannot create %s: %s\n", path, strerror(errno));
    }
}

int kd_probe(int argc, char **argv)
{
    (void)argc; (void)argv;
    char stub[PATH_MAX], root[PATH_MAX];
    const char *env_stub = getenv("KD_STUB");
    if ((!env_stub || !realpath(env_stub, stub)) && !realpath("stub-x64", stub)) {
        fprintf(stderr, "[kd] no stub-x64\n");
        return 1;
    }
    if (!getcwd(root, sizeof root)) return 1;
    setenv("BOX64_NOBANNER", "1", 1);
    setenv("BOX64_SHOWSEGV", "1", 1);
    // Tuned defaults for Keep Driving (measured in the city minigame): fast NaN/rounding
    // and yielding on PAUSE. kd_config.txt can still override any of them.
    setenv("BOX64_DYNAREC_FASTNAN", "1", 1);
    setenv("BOX64_DYNAREC_FASTROUND", "1", 1);
    setenv("BOX64_DYNAREC_PAUSE", "1", 0);
    // Persist the Box64 JIT cache beside the game; kd_config.txt can override it.
    setenv("BOX64_DYNACACHE", "1", 0);
    setenv("BOX64_DYNACACHE_FOLDER", "box64cache", 0);
    setenv("M1_LIST_MISSING", "1", 1);
    shim_set_root(root);
    kd_prepare_profile_dirs(root);
    const char *saves = getenv("KD_SAVE_DIR");
    if (saves && *saves) {
        shim_set_redirect("C:\\Users\\Player\\AppData\\Local\\KeepDriving", saves);
        fprintf(stderr, "[kd] saves redirect -> %s\n", saves);
    }
    shim_set_exe("KeepDriving.exe");
    kd_read_config();

    extern char **environ;
    size_t count = 0;
    while (environ[count]) ++count;
    char **saved = calloc(count + 1, sizeof *saved);
    if (!saved) return 2;
    for (size_t i = 0; i < count; ++i)
        if (!(saved[i] = strdup(environ[i]))) return 2;
    int status = bx_init(stub);
    environ = saved;
    if (status) {
        fprintf(stderr, "[kd] bx_init failed: %d\n", status);
        return 2;
    }

    pe_image_t img = {0};
    if (pe_load("KeepDriving.exe", &img) || !img.entry_rva) {
        fprintf(stderr, "[kd] pe_load KeepDriving.exe failed\n");
        return 3;
    }
    kd_set_image(img.base, img.size);
    shim_set_image(img.base, img.size, img.tls_rva);
    shim_note_image(img.base, img.size);
    seh_set_image(&img);
    shim_thread_attach(1);

    if (img.tls_rva) {
        u64 *cb = *(u64 **)(img.base + img.tls_rva + 24);
        for (; cb && *cb; ++cb)
            bx_call((void *)*cb, 3, (u64)img.base, (u64)1, (u64)0);
    }

    fprintf(stderr, "[kd] entering KeepDriving.exe at %p\n", img.base + img.entry_rva);
    if (getenv("KD_GAMEPAD_PRESENT")) {
        extern void kd_pad_mark_connected(void);
        kd_pad_mark_connected();
        fprintf(stderr, "[kd] gamepad present at startup\n");
    }
    u32 code = bx_call(img.base + img.entry_rva, 0);
    fprintf(stderr, "[kd] KeepDriving.exe returned %u\n", code);
    return 9;
}
