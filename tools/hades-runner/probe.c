#include "shim.h"
#include "wsi.h"
#include "widescreen.h"
#include "fps_menu_blob.h"
#include <unistd.h>
#include <limits.h>
#include <math.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/system_properties.h>
#include <android/log.h>

extern bx_import_t hades_crt[], hades_math[], hades_platform[], hades_jump[], hades_launch[];
extern bx_import_t hades_extra[], hades_kernel[], hades_display[], hades_stdio[], video_imports[];
int video_attach(void);
void *video_export(bx_import_t *im);

// embed.c (shared with PortHub's IL2CPP loader) asks for IL2CPP loader options; Hades has no il2cpp.properties.
const char* loader_cfg(const char* key)
{
    (void)key;
    return NULL;
}
void *audio_import(const char *, const char *);
void *sdl_impl(const char *name);
int test_vulkan(void);
int launch(pe_image_t *img);
void shim_note_image(uint8_t *, size_t);

// Box64: registrar un PE cargado por el runner como mapping con archivo para que
// DynaCache asocie y serialice sus bloques JIT (si no, van a la lista global).
void RecordEnvMappings(uintptr_t addr, size_t length, int fd);
void hades_register_pe(const char *path, const void *base, size_t size)
{
    int fd = open(path, O_RDONLY);
    if (fd < 0) {
        fprintf(stderr, "[hades] no se pudo abrir %s para DynaCache: %s\n", path, strerror(errno));
        __android_log_print(ANDROID_LOG_WARN, "hades_cache", "no se pudo abrir %s para DynaCache: %s", path, strerror(errno));
        return;
    }
    RecordEnvMappings((uintptr_t)base, size, fd);
    close(fd);
    __android_log_print(ANDROID_LOG_INFO, "hades_cache", "dynacache: PE registrado %s (%zu KB)", path, size >> 10);
    fprintf(stderr, "[hades] PE registrado para DynaCache: %s (%zu KB)\n", path, size >> 10);
}

void hades_dynacache_stats(const char *dir, int *files, long long *bytes)
{
    *files = 0; *bytes = 0;
    DIR *d = dir ? opendir(dir) : NULL;
    if (!d) return;
    for (struct dirent *e; (e = readdir(d)); ) {
        size_t n = strlen(e->d_name);
        if (n <= 6 || strcmp(e->d_name + n - 6, ".box64")) continue;
        char p[PATH_MAX];
        struct stat st;
        if (snprintf(p, sizeof p, "%s/%s", dir, e->d_name) < (int)sizeof p &&
            !stat(p, &st) && S_ISREG(st.st_mode)) { ++*files; *bytes += st.st_size; }
    }
    closedir(d);
}

// The polygon solver initializes its minimum overlap from this MSVC data
// export. A callable bridge would make it read instruction bytes as a float.
static const float positive_infinity = INFINITY;
static bx_import_t finf = {"MSVCP140.dll", "_FInf", (void *)&positive_infinity, 0};

void *__real_bx_import_bridge(bx_import_t *);
void *__wrap_bx_import_bridge(bx_import_t *im)
{
    if (im == &finf) return im->fn;
    void *guest = video_export(im);
    return guest ? guest : __real_bx_import_bridge(im);
}

// The Unity fallback table has 512 slots. The Hades engine imports over 800
// symbols. Keep probe-owned records stable for the lifetime of Box64.
bx_import_t *__wrap_shim_lookup(const char *dll, const char *name)
{
    if (!strcasecmp(dll, finf.dll) && !strcmp(name, finf.name)) return &finf;
    bx_import_t *tables[] = {
        video_imports, hades_stdio, hades_display, hades_extra, hades_kernel, hades_jump, hades_launch,
        hades_crt, hades_math, hades_platform, shim_seh_table, shim_core_table,
        shim_misc_table, shim_extra_table
    };
    for (size_t i = 0; i < sizeof tables / sizeof tables[0]; ++i)
        for (bx_import_t *p = tables[i]; p->name; ++p)
            if (!strcasecmp(dll, p->dll) && !strcmp(name, p->name)) return p;
    bx_import_t *im = calloc(1, sizeof *im);
    if (!im) abort();
    if (!strcasecmp(dll, "SDL2.dll")) im->fn = sdl_impl(name);
    else im->fn = audio_import(dll, name);
    im->dll = strdup(dll);
    im->name = strdup(name);
    return im;
}

// In-game Display settings: the runner does the frame limiting, the engine
// gets a fourth toggle button below VSync and writes the chosen index into
// the injected state word. The native presenter reads it every frame.
enum { FPS_CAVE_RVA = 0x4d3660, FPS_UPDATE_OFF = 0x9d, FPS_STATE_OFF = 0x144 };
static const int fps_limits[] = { 0, 30, 60, 90, 120, 144 };
static const char *const fps_names[] = { "AUTO", "30", "60", "90", "120", "144" };
static char hades_fps_file[PATH_MAX];
static int hades_fps_choice;
static volatile int *hades_fps_state;

static int fps_valid(int choice) { return choice >= 0 && choice < (int)(sizeof fps_limits / sizeof fps_limits[0]); }
int hades_fps_choice_now(void)
{
    int choice = hades_fps_state ? *hades_fps_state : hades_fps_choice;
    return fps_valid(choice) ? choice : 0;
}
int hades_fps_limit_now(void) { return fps_limits[hades_fps_choice_now()]; }
void hades_fps_persist(int choice)
{
    if (!fps_valid(choice) || !hades_fps_file[0]) return;
    FILE *f = fopen(hades_fps_file, "w");
    if (!f) return;
    fprintf(f, "%d", fps_limits[choice]);
    if (!fclose(f)) fprintf(stderr, "[hades] saved frame limit %d\n", fps_limits[choice]);
}

static void read_fps_choice(void)
{
    hades_fps_choice = 0;
    FILE *f = fopen(hades_fps_file, "r");
    if (f) {
        int value = 0;
        if (fscanf(f, "%d", &value) == 1)
            for (int i = 0; i < (int)(sizeof fps_limits / sizeof fps_limits[0]); ++i)
                if (fps_limits[i] == value) { hades_fps_choice = i; break; }
        fclose(f);
    }
    fprintf(stderr, "[hades] frame limit %d (%s)\n", fps_limits[hades_fps_choice], fps_names[hades_fps_choice]);
}

static char *read_text(const char *path, size_t *length)
{
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) { fclose(f); return NULL; }
    long size = ftell(f);
    if (size < 0) { fclose(f); return NULL; }
    rewind(f);
    char *text = malloc((size_t)size + 1);
    if (!text) { fclose(f); return NULL; }
    if (fread(text, 1, (size_t)size, f) != (size_t)size) { free(text); fclose(f); return NULL; }
    fclose(f);
    text[size] = 0;
    if (length) *length = (size_t)size;
    return text;
}

static int write_text(const char *path, const char *text, size_t length)
{
    char temp[PATH_MAX];
    if (snprintf(temp, sizeof temp, "%s.porthub-tmp", path) >= (int)sizeof temp) return 0;
    FILE *f = fopen(temp, "wb");
    if (!f) return 0;
    int ok = fwrite(text, 1, length, f) == length;
    if (fclose(f)) ok = 0;
    if (!ok) { unlink(temp); return 0; }
    if (rename(temp, path)) { unlink(temp); return 0; }
    return 1;
}

static int replace_text(const char *path, size_t prefix, const char *middle, size_t suffix_at,
                        const char *source, size_t source_len)
{
    size_t mid_len = strlen(middle), rest = source_len - suffix_at;
    char *out = malloc(prefix + mid_len + rest + 1);
    if (!out) return 0;
    memcpy(out, source, prefix);
    memcpy(out + prefix, middle, mid_len);
    memcpy(out + prefix + mid_len, source + suffix_at, rest);
    out[prefix + mid_len + rest] = 0;
    int ok = write_text(path, out, prefix + mid_len + rest);
    free(out);
    return ok;
}

static const char *newline_of(const char *text) { return strstr(text, "\r\n") ? "\r\n" : "\n"; }

// Add FPSButton below VSyncButton in ResolutionScreen.sjson, inheriting its
// toggle style and geometry. Returns a malloc'd SJSON source.
char *fps_patch_resolution_sjson(const char *source, size_t length, size_t *out_length)
{
    char *text = malloc(length + 1);
    if (!text) return NULL;
    memcpy(text, source, length);
    text[length] = 0;
    char *resolution = strstr(text, "ResolutionButton");
    char *y460 = resolution ? strstr(resolution, "Y = 460") : NULL;
    int move_resolution = y460 && y460 - resolution < 600;
    if (move_resolution) memcpy(y460 + 4, "522", 3);
    if (strstr(text, "FPSButton")) {
        *out_length = length;
        return text;
    }
    char *confirm = strstr(text, "ConfirmButton");
    if (!confirm || !strstr(text, "VSyncButton")) {
        fprintf(stderr, "[hades] ResolutionScreen.sjson has unexpected layout\n");
        *out_length = length;
        return text;
    }
    char *line = confirm;
    while (line > text && line[-1] != '\n') --line;
    const char *nl = newline_of(text);
    char block[512];
    snprintf(block, sizeof block,
        "    FPSButton =%s"
        "    {%s"
        "      InheritFrom = \"VSyncButton\"%s"
        "      AttachTo = \"VSyncButton\"%s"
        "      OffsetX = 0%s"
        "      OffsetY = 62%s"
        "      Font = \"AlegreyaSansRegular\"%s"
        "      HelpTextId = \"ResolutionScreen_FPS\"%s"
        "    }%s"
        "%s", nl, nl, nl, nl, nl, nl, nl, nl, nl, nl);
    size_t prefix = (size_t)(line - text), mid = strlen(block), rest = length - prefix;
    char *out = malloc(prefix + mid + rest + 1);
    if (!out) { free(text); return NULL; }
    memcpy(out, text, prefix);
    memcpy(out + prefix, block, mid);
    memcpy(out + prefix + mid, text + prefix, rest);
    out[prefix + mid + rest] = 0;
    free(text);
    *out_length = prefix + mid + rest;
    fprintf(stderr, "[hades] added FPS button to Display settings\n");
    return out;
}

static void patch_resolution_screen(const char *root)
{
    char path[PATH_MAX];
    snprintf(path, sizeof path, "%s/Content/Game/GUI/ResolutionScreen.sjson", root);
    size_t length = 0;
    char *text = read_text(path, &length);
    if (!text) return;
    size_t out_len = 0;
    char *out = fps_patch_resolution_sjson(text, length, &out_len);
    if (out) {
        if (out_len != length || memcmp(out, text, length)) write_text(path, out, out_len);
        free(out);
    }
    free(text);
}

// HelpText files: give ResolutionScreen_FPS a description in every installed
// language file (Spanish localized, English fallback).
static void patch_one_help(const char *path)
{
    size_t length = 0;
    char *text = read_text(path, &length);
    if (!text) return;
    if (strstr(text, "ResolutionScreen_FPS")) { free(text); return; }
    char *vsync = strstr(text, "ResolutionScreen_VSync");
    if (!vsync) { free(text); return; }
    char *close = strchr(vsync, '}');
    if (!close) { free(text); return; }
    char *insert = close + 1;
    char *nl_pos = strchr(insert, '\n');
    if (nl_pos) insert = nl_pos + 1;
    const char *nl = newline_of(text);
    const char *description = strstr(path, "/es/")
        ? "Limita los fotogramas por segundo del juego. AUTO sigue la frecuencia de la pantalla."
        : "Limits the game's frame rate. AUTO follows the display refresh rate.";
    char block[512];
    snprintf(block, sizeof block,
        "    {%s"
        "      Id = \"ResolutionScreen_FPS\"%s"
        "      DisplayName = \"Fps\"%s"
        "      Description = \"%s\"%s"
        "    }%s", nl, nl, nl, description, nl, nl);
    size_t prefix = (size_t)(insert - text);
    replace_text(path, prefix, block, prefix, text, length);
    free(text);
}

static void patch_help_texts(const char *root)
{
    char base[PATH_MAX];
    snprintf(base, sizeof base, "%s/Content/Game/Text", root);
    DIR *dir = opendir(base);
    if (!dir) return;
    struct dirent *language;
    while ((language = readdir(dir))) {
        if (language->d_name[0] == '.') continue;
        char folder[PATH_MAX];
        snprintf(folder, sizeof folder, "%s/%s", base, language->d_name);
        DIR *files = opendir(folder);
        if (!files) continue;
        struct dirent *file;
        while ((file = readdir(files))) {
            if (strncmp(file->d_name, "HelpText.", 9) || strstr(file->d_name, ".porthub-tmp")) continue;
            char path[PATH_MAX];
            snprintf(path, sizeof path, "%s/%s", folder, file->d_name);
            patch_one_help(path);
        }
        closedir(files);
    }
    closedir(dir);
}

static void install_fps_files(const char *root)
{
    patch_resolution_screen(root);
    patch_help_texts(root);
}

static int patch_relative(unsigned char *site, const unsigned char *original, size_t size,
                          unsigned char opcode, uintptr_t target, const char *label)
{
    if (memcmp(site, original, size)) {
        fprintf(stderr, "[hades] %s patch skipped: engine bytes differ\n", label);
        return 0;
    }
    uintptr_t page = (uintptr_t)site & ~(uintptr_t)4095;
    if (mprotect((void *)page, 4096, PROT_READ | PROT_WRITE | PROT_EXEC)) return 0;
    int64_t delta = (int64_t)target - (int64_t)((uintptr_t)site + 5);
    if (delta < INT32_MIN || delta > INT32_MAX) return 0;
    int32_t relative = (int32_t)delta;
    site[0] = opcode;
    memcpy(site + 1, &relative, sizeof relative);
    for (size_t i = 5; i < size; ++i) site[i] = 0x90;
    __builtin___clear_cache((char *)site, (char *)site + size);
    mprotect((void *)page, 4096, PROT_READ | PROT_EXEC);
    return 1;
}

static void install_fps_hook(pe_image_t *img, int choice)
{
    unsigned char *cave = img->base + FPS_CAVE_RVA;
    static const unsigned char init_original[5] = { 0xba, 0x10, 0x00, 0x00, 0x00 };
    static const unsigned char update_original[5] = { 0x48, 0x8b, 0x5c, 0x24, 0x30 };
    size_t blob_size = sizeof fps_menu_blob;
    for (size_t i = 0; i < blob_size; ++i) {
        if (cave[i]) {
            fprintf(stderr, "[hades] FPS menu hook skipped: code cave is not empty\n");
            return;
        }
    }
    uintptr_t cave_page = (uintptr_t)cave & ~(uintptr_t)4095;
    if (mprotect((void *)cave_page, 4096, PROT_READ | PROT_WRITE | PROT_EXEC)) {
        fprintf(stderr, "[hades] FPS menu hook skipped: cannot make code cave writable\n");
        return;
    }
    memcpy(cave, fps_menu_blob, blob_size);
    __builtin___clear_cache((char *)cave, (char *)cave + blob_size);

    // Both hooks are 5-byte instructions followed by the next original opcode.
    if (!patch_relative(img->base + 0x1cda75, init_original, sizeof init_original, 0xe8,
                        (uintptr_t)cave, "FPS init") ||
        !patch_relative(img->base + 0x1ce782, update_original, sizeof update_original, 0xe9,
                        (uintptr_t)cave + FPS_UPDATE_OFF, "FPS update")) {
        return;
    }
    volatile int *state = (volatile int *)(cave + FPS_STATE_OFF);
    *state = choice;
    hades_fps_state = state;
    fprintf(stderr, "[hades] FPS menu hook installed\n");
}

int hades_probe(int argc, char **argv)
{
    char stub[PATH_MAX], root[PATH_MAX];
    if (!realpath("stub-x64", stub) || !getcwd(root, sizeof root)) return 1;
    hades_vk_ensure();
    fprintf(stderr, "[hades] Vulkan loader: %s\n", hades_vk_using_custom() ? "custom driver" : "Android system");
    snprintf(hades_fps_file, sizeof hades_fps_file, "%s/porthub_fps.txt", root);
    read_fps_choice();
    extern void display_size(int *width, int *height);
    int display_w = 0, display_h = 0;
    display_size(&display_w, &display_h);
    int widescreen = widescreen_prepare(root, display_w, display_h);
    if (widescreen) patch_help_texts(root);
    else install_fps_files(root);
    setenv("BOX64_NOBANNER", "1", 1);
    setenv("BOX64_SHOWSEGV", "1", 1);
    // Perfil Box64 experimental (apagado por defecto): debug.porthub.hades.box64=1|2.
    // 1 = bloques mayores/avanzados y NaN/round rápidos; 2 = además PAUSE, SAFEFLAGS=0,
    // SEP=2, WAIT=0 y atomics alineadas. Se lee una sola vez, antes de bx_init.
    {
        char prof[PROP_VALUE_MAX];
        int nivel = __system_property_get("debug.porthub.hades.box64", prof) > 0 ? atoi(prof) : 0;
        if (nivel >= 1) {
            setenv("BOX64_DYNAREC_FORWARD", "1024", 1);
            setenv("BOX64_DYNAREC_BIGBLOCK", "3", 1);
            setenv("BOX64_DYNAREC_FASTNAN", "1", 1);
            setenv("BOX64_DYNAREC_FASTROUND", "1", 1);
            setenv("BOX64_DYNAREC_SEP", "1", 1);
            setenv("BOX64_DYNACACHE_COMPRESS", "0", 1);
        } else {
            setenv("BOX64_DYNAREC_FASTNAN", "0", 1);
            setenv("BOX64_DYNAREC_FASTROUND", "0", 1);
        }
        if (nivel >= 2) {
            setenv("BOX64_DYNAREC_PAUSE", "1", 1);
            setenv("BOX64_DYNAREC_SAFEFLAGS", "0", 1);
            setenv("BOX64_DYNAREC_SEP", "2", 1);
            setenv("BOX64_DYNAREC_WAIT", "0", 1);
            setenv("BOX64_DYNAREC_ALIGNED_ATOMICS", "1", 1);
        }
        if (nivel > 0) fprintf(stderr, "[hades] perfil Box64 experimental nivel=%d\n", nivel);
    }
    // DynaCache de Box64 en una carpeta privada y persistente: guarda las traducciones
    // ARM64 de Hades.exe/EngineWin64sv.dll para reutilizarlas en el siguiente arranque.
    setenv("BOX64_DYNACACHE", "1", 1);
    char dynacache_dir[PATH_MAX];
    if (snprintf(dynacache_dir, sizeof dynacache_dir, "%s/dynacache", root) < (int)sizeof dynacache_dir) {
        if (mkdir(dynacache_dir, 0700) && errno != EEXIST) {
            __android_log_print(ANDROID_LOG_WARN, "hades_cache", "no se pudo crear %s: %s", dynacache_dir, strerror(errno));
        } else {
            setenv("BOX64_DYNACACHE_FOLDER", dynacache_dir, 1);
            int files = 0;
            long long bytes = 0;
            hades_dynacache_stats(dynacache_dir, &files, &bytes);
            __android_log_print(ANDROID_LOG_INFO, "hades_cache",
                "dynacache: %d archivos, %lld bytes antes de bx_init (%s)", files, bytes, dynacache_dir);
            fprintf(stderr, "[hades] dynacache: %d files, %lld bytes (%s)\n", files, bytes, dynacache_dir);
        }
    } else {
        __android_log_print(ANDROID_LOG_WARN, "hades_cache", "ruta de dynacache demasiado larga (%s)", root);
    }
    shim_set_root(root);
    shim_set_exe("Hades.exe");
    // Box64 temporarily replaces environ during initialization. Its setenv
    // calls can invalidate the saved array in an Android app process.
    extern char **environ;
    size_t count = 0;
    while (environ[count]) ++count;
    char **saved = calloc(count + 1, sizeof *saved);
    if (!saved) return 2;
    for (size_t i = 0; i < count; ++i)
        if (!(saved[i] = strdup(environ[i]))) return 2;
    int status = bx_init(stub);
    environ = saved;
    if (status) return 2;
    pe_image_t img = {0};
    if (pe_load("EngineWin64sv.dll", &img) || !img.export_rva) return 3;
    hades_register_pe("EngineWin64sv.dll", img.base, img.size);
    if (widescreen && !widescreen_patch_engine(img.base, img.size)) {
        fprintf(stderr, "[hades] widescreen: engine patch failed; restoring 16:9 UI\n");
        widescreen_restore_files(root);
        install_fps_files(root);
        widescreen = 0;
    }
    install_fps_hook(&img, hades_fps_choice);
    shim_set_image(img.base, img.size, img.tls_rva);
    shim_note_image(img.base, img.size);
    seh_set_image(&img);
    shim_thread_attach(1);
    void *bound = pe_export(&img, "LZ4_compressBound_native");
    if (!bound || !pe_export(&img, "AppMain") || !pe_export(&img, "InitWindow")) return 4;
    u32 n = bx_call(bound, 1, (u64)4096);
    fprintf(stderr, "[hades] LZ4 bound(4096) = %u\n", n);
    if (n != 4096 + 4096 / 255 + 16) return 5;
    extern int has_window;
    if (!has_window && test_vulkan()) return 10;
    if (argc == 1) return 0;
    if (argc != 2 || (strcmp(argv[1], "--attach") && strcmp(argv[1], "--launch"))) return 6;
    if (!video_attach()) return 15;
    if (img.tls_rva) {
        u64 *cb = *(u64 **)(img.base + img.tls_rva + 24);
        for (; cb && *cb; ++cb) bx_call((void *)*cb, 3, (u64)img.base, (u64)1, (u64)0);
    }
    fprintf(stderr, "[hades] process attach\n");
    u32 ok = bx_call(img.base + img.entry_rva, 3, (u64)img.base, (u64)1, (u64)0);
    fprintf(stderr, "[hades] DllMain returned %u\n", ok);
    if (!ok) return 7;
    return !strcmp(argv[1], "--launch") ? launch(&img) : 0;
}
