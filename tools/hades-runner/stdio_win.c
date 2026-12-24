// MS x64 variadic arguments occupy consecutive eight-byte slots, including
// promoted doubles. Format the narrow diagnostics used during startup.
#include "shim.h"
#include "movie_path.h"
#include <limits.h>

static int format(char *dst, size_t cap, const char *fmt, const u64 *args)
{
    size_t used = 0;
    if (!dst) cap = 0;
    if (cap > INT_MAX) cap = INT_MAX; // MSVC uses SIZE_MAX for vsprintf
    if (cap) dst[0] = 0;
    while (*fmt) {
        char *out = used < cap ? dst + used : NULL;
        size_t room = used < cap ? cap - used : 0;
        if (*fmt != '%' || fmt[1] == '%') {
            if (*fmt == '%') ++fmt;
            if (room > 1) { out[0] = *fmt; out[1] = 0; }
            ++fmt; ++used;
            continue;
        }
        const char *start = fmt++;
        fmt += strspn(fmt, "-+ #0");
        fmt += strspn(fmt, "0123456789");
        if (*fmt == '.') { ++fmt; fmt += strspn(fmt, "0123456789"); }
        size_t prefix = fmt - start;
        if (prefix > 24) return -1;
        char spec[32] = {0};
        memcpy(spec, start, prefix);
        int wide = *fmt == 'l' || *fmt == 'w';
        int large = !strncmp(fmt, "ll", 2) || *fmt == 'z' || *fmt == 't';
        if (!strncmp(fmt, "I64", 3)) { large = 1; fmt += 3; }
        else fmt += strspn(fmt, "hlztw");
        char code = *fmt++;
        if (!code || !strchr("sScdiuoxXpfFeEgG", code)) return -1;
        if (large && strchr("diuoxX", code)) strcat(spec, "ll");
        spec[strlen(spec)] = code == 'S' ? 's' : code;
        u64 arg = *args++;
        int n;
        if (code == 's' || code == 'S') {
            char *converted = arg && (wide || code == 'S') ? w2u((WCHAR16 *)arg, -1) : NULL;
            n = snprintf(out, room, spec, converted ? converted : arg ? (char *)arg : "(null)");
            free(converted);
        } else if (strchr("fFeEgG", code)) {
            double d;
            memcpy(&d, &arg, sizeof d);
            n = snprintf(out, room, spec, d);
        } else if (code == 'p') n = snprintf(out, room, spec, (void *)arg);
        else if (strchr("dic", code)) n = large && code != 'c' ?
            snprintf(out, room, spec, (long long)arg) : snprintf(out, room, spec, (int)arg);
        else n = large ? snprintf(out, room, spec, (unsigned long long)arg) :
                         snprintf(out, room, spec, (unsigned)arg);
        if (n < 0 || used + n > INT_MAX) return -1;
        used += n;
    }
    return (int)used;
}

// Variantes clásicas msvcrt: en MSVC x64 va_list apunta a slots de 8 bytes, igual que en __stdio_common_*.
static int kd_vsprintf(char *out, const char *fmt, const u64 *args) { return format(out, INT_MAX, fmt, args); }
static int kd_vsnprintf(char *out, size_t cap, const char *fmt, const u64 *args) { return format(out, cap, fmt, args); }
static int kd_vfprintf2(FILE *f, const char *fmt, const u64 *args)
{
    char buf[4096];
    int n = format(buf, sizeof buf, fmt, args);
    if (f && n > 0) fwrite(buf, 1, (size_t)n, f);
    return n;
}

static int common(u64 flags, char *out, size_t cap, const char *fmt, void *locale, const u64 *args)
{
    (void)locale;
    int n = format(out, cap, fmt, args);
    return !(flags & 2) && n >= 0 && (size_t)n >= cap ? -1 : n;
}

static FILE *stream(unsigned i) { return i == 1 ? stdout : i == 2 ? stderr : stdin; }
static int print(u64 flags, FILE *f, const char *fmt, void *locale, const u64 *args)
{
    (void)flags; (void)locale;
    char buf[2048];
    int n = format(buf, sizeof buf, fmt, args);
    if (f == stdout || f == stderr) fprintf(stderr, "[crt] %s", buf);
    return n;
}

#include <errno.h>
#include <sys/stat.h>
#include <unistd.h>
static int seek32(FILE *f, int32_t offset, int whence) { return fseek(f, offset, whence); }
static FILE *open_wide(const WCHAR16 *name, const WCHAR16 *mode, int share)
{
    (void)share;
    char *path = map_path(name);
    char *m = w2u(mode, -1);
    FILE *file = NULL;
    struct stat st;
    if (!strncmp(path, "Content/", 8)) fprintf(stderr, "[io] %s %s\n", path, m);
    if (strstr(path, "../") || (*path == '/' &&
        (strncmp(path, shim_root(), strlen(shim_root())) || path[strlen(shim_root())] != '/')))
        errno = EACCES;
    else if (!stat(path, &st) && S_ISDIR(st.st_mode)) errno = EISDIR;
    else {
        file = fopen(path, m);
        // Keep the direct path first so other installs and mods are unchanged.
        char alt[PATH_MAX];
        if (!file && movie_720p_fallback(path, alt, sizeof alt)) file = fopen(alt, m);
    }
    free(path);
    free(m);
    return file;
}
static int safe_open(FILE **f, const WCHAR16 *name, const WCHAR16 *mode)
{
    if (!f) return EINVAL;
    *f = open_wide(name, mode, 0);
    return *f ? 0 : errno;
}
static int scan(u64 flags, const char *text, size_t n, const char *fmt, void *locale, u64 *args)
{
    (void)flags; (void)locale;

    if (!strcmp(fmt, "%d") && n == SIZE_MAX) return sscanf(text, "%d", (int *)args[0]);
    return 0;
}
#define IO(name, fn) {"api-ms-win-crt-stdio-l1-1-0.dll", name, (void *)(fn), 0}
bx_import_t hades_stdio[] = {
    IO("__stdio_common_vsprintf", common), IO("__stdio_common_vsprintf_s", common),
    IO("vsprintf", kd_vsprintf), IO("vsnprintf", kd_vsnprintf), IO("vfprintf", kd_vfprintf2),
    IO("__stdio_common_vsscanf", scan),
    IO("_wfopen_s", safe_open), IO("_wfsopen", open_wide),
    IO("fclose", fclose), IO("fread", fread), IO("fwrite", fwrite),
    IO("fflush", fflush), IO("feof", feof), IO("ferror", ferror),
    IO("fseek", seek32), IO("_fseeki64", fseeko), IO("ftell", ftell), IO("fgets", fgets),
    IO("fgetc", fgetc), IO("getc", getc), IO("rewind", rewind),
    IO("_fileno", fileno), IO("_isatty", isatty),
    IO("__acrt_iob_func", stream), IO("__stdio_common_vfprintf", print),
    {0}
};
