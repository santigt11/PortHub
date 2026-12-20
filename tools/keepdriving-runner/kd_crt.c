// UCRT functions DXVK's Windows x64 DLLs import. Wildcard: Windows wide
// strings are UTF-16 (2 bytes per code unit), while bionic's wchar_t is 32-bit,
// so every wcs* entry here works on WCHAR16 arrays, never on native wcs*.
#include "shim.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <time.h>
#include <math.h>
#include <locale.h>
#include <unistd.h>
#include <pthread.h>
#include <sys/random.h>
#include <sys/stat.h>

typedef uint16_t wc16;
typedef uint8_t u8;
typedef uint16_t u16;
typedef uint32_t u32;
typedef uint64_t u64;

static size_t w16len(const wc16 *s) { size_t n = 0; while (s && s[n]) ++n; return n; }
static int w16cmp(const wc16 *a, const wc16 *b)
{
    while (*a && *a == *b) { ++a; ++b; }
    return (int)*a - (int)*b;
}
static int w16ncmp(const wc16 *a, const wc16 *b, size_t n)
{
    for (size_t i = 0; i < n; ++i) {
        if (a[i] != b[i]) return (int)a[i] - (int)b[i];
        if (!a[i]) return 0;
    }
    return 0;
}
static int w16icmp(const wc16 *a, const wc16 *b)
{
    while (*a && *b) {
        wc16 x = *a >= 'A' && *a <= 'Z' ? *a + 32 : *a;
        wc16 y = *b >= 'A' && *b <= 'Z' ? *b + 32 : *b;
        if (x != y) return (int)x - (int)y;
        ++a; ++b;
    }
    return (int)*a - (int)*b;
}
static size_t kd_wcslen(const wc16 *s) { return w16len(s); }
static size_t kd_wcsnlen(const wc16 *s, size_t n)
{
    size_t i = 0; while (i < n && s[i]) ++i; return i;
}
static int kd_wcscmp(const wc16 *a, const wc16 *b) { return w16cmp(a, b); }
static int kd_wcsncmp(const wc16 *a, const wc16 *b, size_t n) { return w16ncmp(a, b, n); }
static int kd_wcsicmp(const wc16 *a, const wc16 *b) { return w16icmp(a, b); }
static int kd_wcsicmp_u16(const wc16 *a, const wc16 *b) { return w16icmp(a, b); }
static int kd_wcscoll(const wc16 *a, const wc16 *b) { return w16cmp(a, b); }
static size_t kd_wcsxfrm(wc16 *dst, const wc16 *src, size_t n)
{
    size_t len = w16len(src);
    if (dst && n) { size_t c = len < n - 1 ? len : n - 1; memcpy(dst, src, c * 2); dst[c] = 0; }
    return len;
}
static int kd_iswctype(u32 c, u32 type)
{
    (void)type;
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
}
static u32 kd_wctype(const char *name)
{
    (void)name; return 1;
}
static u32 kd_towlower(u32 c) { return c >= 'A' && c <= 'Z' ? c + 32 : c; }
static u32 kd_towupper(u32 c) { return c >= 'a' && c <= 'z' ? c - 32 : c; }

// UTF-8 <-> UTF-16 (BMP + surrogate pairs)
static int utf8_decode(const char *s, size_t n, u32 *out, size_t *used)
{
    if (!n || !s) { *used = 0; return 0; }
    const u8 *p = (const u8 *)s;
    if (p[0] < 0x80) { *out = p[0]; *used = 1; return 0; }
    if ((p[0] & 0xE0) == 0xC0 && n >= 2) { *out = ((p[0] & 0x1F) << 6) | (p[1] & 0x3F); *used = 2; return 1; }
    if ((p[0] & 0xF0) == 0xE0 && n >= 3) {
        *out = ((p[0] & 0x0F) << 12) | ((p[1] & 0x3F) << 6) | (p[2] & 0x3F); *used = 3; return 1;
    }
    if ((p[0] & 0xF8) == 0xF0 && n >= 4) {
        *out = ((p[0] & 0x07) << 18) | ((p[1] & 0x3F) << 12) | ((p[2] & 0x3F) << 6) | (p[3] & 0x3F);
        *used = 4; return 2;
    }
    *out = 0xFFFD; *used = 1; return 1;
}
static size_t kd_mbrtowc(wc16 *pwc, const char *s, size_t n, void *state)
{
    (void)state;
    if (!s) return 0;
    u32 cp; size_t used;
    int units = utf8_decode(s, n, &cp, &used);
    if (!cp) { if (pwc) *pwc = 0; return 0; }
    if (units == 2 && cp > 0xFFFF) {
        if (pwc) { pwc[0] = (wc16)(0xD800 + ((cp - 0x10000) >> 10)); pwc[1] = (wc16)(0xDC00 + ((cp - 0x10000) & 0x3FF)); }
        used = 3; // keep the fourth byte for the low surrogate call
        // Simple callers (DXVK) only convert BMP paths; still keep progress.
        return used;
    }
    if (pwc) *pwc = (wc16)cp;
    return used;
}
static size_t kd_mbsrtowcs(wc16 *dst, const char **src, size_t len, void *state)
{
    (void)state;
    if (!src || !*src) return 0;
    const char *p = *src; size_t count = 0;
    while (len == 0 || count + 1 < len) {
        u32 cp; size_t used;
        utf8_decode(p, strlen(p), &cp, &used);
        if (!cp) {
            if (dst) dst[count] = 0;
            *src = NULL;
            return count;
        }
        if (dst) dst[count++] = (wc16)cp;
        else ++count;
        p += used;
    }
    if (dst) dst[count] = 0;
    *src = p;
    return count;
}
static size_t kd_wcrtomb(char *dst, wc16 wc, void *state)
{
    (void)state;
    if (!dst) return 1;
    if (wc < 0x80) { dst[0] = (char)wc; return 1; }
    if (wc < 0x800) { dst[0] = (char)(0xC0 | (wc >> 6)); dst[1] = (char)(0x80 | (wc & 0x3F)); return 2; }
    dst[0] = (char)(0xE0 | (wc >> 12)); dst[1] = (char)(0x80 | ((wc >> 6) & 0x3F)); dst[2] = (char)(0x80 | (wc & 0x3F));
    return 3;
}

static u64 kd_strtoul(const char *s, char **end, int base) { return (u32)strtoul(s, end, base); }
static u64 kd_strtoull(const char *s, char **end, int base) { return strtoull(s, end, base); }
static char *kd_getenv(const char *name) { return getenv(name); }
static char *kd_setlocale(int cat, const char *loc)
{
    (void)cat;
    if (!loc || !*loc || !strcmp(loc, "C") || !strcmp(loc, "POSIX")) return (char *)"C";
    return (char *)"C";
}
static void *kd_localeconv(void)
{
    static struct { char *a[10]; char b[16]; } lc = { {(char *)".", (char *)"", (char *)"", (char *)"", (char *)"", (char *)"", (char *)"", (char *)"", (char *)"", (char *)""}, {0} };
    return &lc;
}
static int kd_mb_cur_max(void) { return 1; }
static int kd_fstat64(int fd, void *out)
{
    struct stat st;
    if (fstat(fd, &st)) { errno = EBADF; return -1; }
    u8 *p = out; memset(p, 0, 48);
    *(u32 *)(p + 0) = (u32)st.st_dev;
    *(u16 *)(p + 4) = (u16)st.st_ino;
    *(u16 *)(p + 6) = (u16)st.st_mode;
    *(u16 *)(p + 8) = (u16)st.st_nlink;
    *(u16 *)(p + 10) = (u16)st.st_uid;
    *(u16 *)(p + 12) = (u16)st.st_gid;
    *(int64_t *)(p + 16) = (int64_t)st.st_size;
    *(int64_t *)(p + 24) = (int64_t)st.st_atime;
    *(int64_t *)(p + 32) = (int64_t)st.st_mtime;
    *(int64_t *)(p + 40) = (int64_t)st.st_ctime;
    return 0;
}
static int kd_lock_file(FILE *f) { (void)f; return 0; }
static int kd_unlock_file(FILE *f) { (void)f; return 0; }
static float kd_fmaxf(float a, float b) { return fmaxf(a, b); }
static float kd_fminf(float a, float b) { return fminf(a, b); }
static float kd_powf(float a, float b) { return powf(a, b); }
static float kd_roundf(float a) { return roundf(a); }
static FILE *kd_fdopen(int fd, const char *mode) { return fdopen(fd, mode); }

static char *w2u_alloc(const wc16 *s)
{
    size_t n = w16len(s), cap = n * 4 + 1;
    char *out = malloc(cap); size_t k = 0;
    for (size_t i = 0; i < n; ++i) {
        u32 c = s[i];
        if (c >= 0xD800 && c <= 0xDBFF && i + 1 < n && s[i + 1] >= 0xDC00 && s[i + 1] <= 0xDFFF) {
            c = 0x10000 + ((c - 0xD800) << 10) + (s[++i] - 0xDC00);
        }
        if (c < 0x80) out[k++] = (char)c;
        else if (c < 0x800) { out[k++] = (char)(0xC0 | (c >> 6)); out[k++] = (char)(0x80 | (c & 0x3F)); }
        else if (c < 0x10000) { out[k++] = (char)(0xE0 | (c >> 12)); out[k++] = (char)(0x80 | ((c >> 6) & 0x3F)); out[k++] = (char)(0x80 | (c & 0x3F)); }
        else { out[k++] = (char)(0xF0 | (c >> 18)); out[k++] = (char)(0x80 | ((c >> 12) & 0x3F)); out[k++] = (char)(0x80 | ((c >> 6) & 0x3F)); out[k++] = (char)(0x80 | (c & 0x3F)); }
    }
    out[k] = 0; return out;
}
static FILE *kd_wfopen(const wc16 *name, const wc16 *mode)
{
    char *n = w2u_alloc(name), *m = w2u_alloc(mode);
    FILE *f = fopen(n, m); free(n); free(m); return f;
}
static int kd_wfopen_s(FILE **out, const wc16 *name, const wc16 *mode)
{
    if (!out) return EINVAL;
    *out = kd_wfopen(name, mode);
    return *out ? 0 : (errno ? errno : EINVAL);
}

// ---- stdio wrappers ----
static FILE *kd_fopen(const char *n, const char *m) { return fopen(n, m); }
static int kd_fclose(FILE *f) { return fclose(f); }
static int kd_fflush(FILE *f) { return fflush(f); }
static size_t kd_fread(void *p, size_t s, size_t n, FILE *f) { return fread(p, s, n, f); }
static size_t kd_fwrite(const void *p, size_t s, size_t n, FILE *f) { return fwrite(p, s, n, f); }
static int kd_fseek(FILE *f, long off, int whence) { return fseek(f, off, whence); }
static int kd_fseeki64(FILE *f, int64_t off, int whence) { return fseeko(f, off, whence); }
static long kd_ftell(FILE *f) { return ftell(f); }
static int64_t kd_ftelli64(FILE *f) { return ftello(f); }
static int kd_fputc(int c, FILE *f) { return fputc(c, f); }
static int kd_putc(int c, FILE *f) { return putc(c, f); }
static int kd_fputs(const char *s, FILE *f) { return fputs(s, f); }
static int kd_getc(FILE *f) { return getc(f); }
static int kd_ungetc(int c, FILE *f) { return ungetc(c, f); }
static int kd_setvbuf(FILE *f, char *buf, int mode, size_t size) { return setvbuf(f, buf, mode, size); }
static int kd_fputwc(wc16 c, FILE *f) { char b[8]; size_t n = kd_wcrtomb(b, c, NULL); return fwrite(b, 1, n, f) == n ? c : -1; }
static int kd_putwc(wc16 c, FILE *f) { return kd_fputwc(c, f); }
static wc16 kd_getwc(FILE *f)
{
    int c = fgetc(f); if (c < 0) return (wc16)0xFFFF;
    if (c < 0x80) return (wc16)c;
    char b[4]; b[0] = (char)c; int extra = (c & 0xE0) == 0xC0 ? 1 : (c & 0xF0) == 0xE0 ? 2 : 3;
    for (int i = 0; i < extra; ++i) { int x = fgetc(f); if (x < 0) return (wc16)0xFFFF; b[i + 1] = (char)x; }
    u32 cp; size_t used; utf8_decode(b, (size_t)extra + 1, &cp, &used);
    return (wc16)cp;
}
static wc16 kd_ungetwc(wc16 c, FILE *f) { (void)c; (void)f; return (wc16)0xFFFF; }
static int kd_fd_fileno(FILE *f) { return fileno(f); }
static int kd_write_fd(int fd, const void *buf, unsigned n) { return (int)write(fd, buf, n); }
static int kd_read_fd(int fd, void *buf, unsigned n) { return (int)read(fd, buf, n); }
static int64_t kd_lseeki64(int fd, int64_t off, int whence) { return lseek(fd, off, whence); }
static intptr_t kd_get_osfhandle(int fd) { return (intptr_t)fd; }
static int kd_rmode(int fd, int mode) { (void)fd; (void)mode; return 0; }
static FILE *kd_iob_func(unsigned idx) { return idx == 0 ? stdout : idx == 1 ? stderr : stdin; }
static int kd_vfwprintf(u64 options, FILE *f, const wc16 *fmt, void *locale, const u64 *args)
{
    (void)options; (void)locale; (void)args;
    if (f && fmt) { char *s = w2u_alloc(fmt); fputs(s, f); free(s); }
    return 0;
}

static void kd_assert(const char *expr, const char *file, unsigned line)
{
    fprintf(stderr, "[ucrt] assertion failed: %s (%s:%u)\n", expr ? expr : "?", file ? file : "?", line);
    abort();
}
static u64 kd_exit_crt(u64 code) { _exit((int)code); }
static u64 kd_beginthreadex(u64 sa, u64 stack, u64 start, u64 arg, u64 flags, u64 tid)
{
    bx_import_t *p = shim_lookup("KERNEL32.dll", "CreateThread");
    if (!p || !p->fn) return 0;
    u64 (*fn)(u64, u64, u64, u64, u64, u64) = (void *)p->fn;
    return fn(sa, stack, start, arg, flags, tid);
}
static void kd_endthreadex(u64 code) { pthread_exit((void *)(uintptr_t)code); }
static void kd_abort(void) { abort(); }
static char *kd_strerror(int err) { return strerror(err); }
static int kd_rand_s(unsigned *out)
{
    if (!out) return EINVAL;
    ssize_t r = getrandom(out, sizeof *out, 0);
    if (r != (ssize_t)sizeof *out) { *out = (unsigned)rand(); }
    return 0;
}
static size_t kd_strftime(char *dst, size_t max, const char *fmt, const struct tm *tm)
{ return strftime(dst, max, fmt, tm); }
static size_t kd_wcsftime(wc16 *dst, size_t max, const wc16 *fmt, const struct tm *tm)
{
    char *f = w2u_alloc(fmt);
    char tmp[256];
    size_t n = strftime(tmp, sizeof tmp, f, tm);
    free(f);
    if (!dst || !max) return n;
    wc16 *w = u2w_dup(tmp);
    size_t len = w16len(w);
    if (len >= max) { free(w); return 0; }
    memcpy(dst, w, (len + 1) * 2);
    free(w);
    return len;
}
static char *kd_strdup_libc(const char *s) { return strdup(s); }
static int kd_strcoll_wrap(const char *a, const char *b) { return strcoll(a, b); }
static size_t kd_strxfrm_wrap(char *d, const char *s, size_t n) { return strxfrm(d, s, n); }
static size_t kd_strnlen_wrap(const char *s, size_t n) { return strnlen(s, n); }

// UCRT setjmp/longjmp are supplied by the VCRUNTIME140 table in crt.c; the
// import hook in probe.c also aliases the api-ms-win-crt-private names to it.

#define CRTD(part, name, fn) {"api-ms-win-crt-" part "-l1-1-0.dll", name, (void *)(fn), 0}
bx_import_t kd_crt_table[] = {
    CRTD("convert", "mbrtowc", kd_mbrtowc), CRTD("convert", "mbsrtowcs", kd_mbsrtowcs),
    CRTD("convert", "strtoul", kd_strtoul), CRTD("convert", "strtoull", kd_strtoull),
    CRTD("convert", "wcrtomb", kd_wcrtomb),
    CRTD("environment", "getenv", kd_getenv),
    CRTD("filesystem", "_fstat64", kd_fstat64), CRTD("filesystem", "_lock_file", kd_lock_file),
    CRTD("filesystem", "_unlock_file", kd_unlock_file),
    CRTD("locale", "___mb_cur_max_func", kd_mb_cur_max), CRTD("locale", "localeconv", kd_localeconv),
    CRTD("locale", "setlocale", kd_setlocale),
    CRTD("math", "fmaxf", kd_fmaxf), CRTD("math", "fminf", kd_fminf),
    CRTD("math", "powf", kd_powf), CRTD("math", "roundf", kd_roundf), CRTD("math", "_fdopen", kd_fdopen),
    CRTD("runtime", "_assert", kd_assert), CRTD("runtime", "_beginthreadex", kd_beginthreadex),
    CRTD("runtime", "_endthreadex", kd_endthreadex), CRTD("runtime", "_exit", kd_exit_crt),
    CRTD("runtime", "abort", kd_abort), CRTD("runtime", "strerror", kd_strerror),
    CRTD("stdio", "__stdio_common_vfwprintf", kd_vfwprintf),
    CRTD("stdio", "_get_osfhandle", kd_get_osfhandle), CRTD("stdio", "_setmode", kd_rmode),
    CRTD("stdio", "_wfopen", kd_wfopen), CRTD("stdio", "_wfopen_s", kd_wfopen_s),
    CRTD("stdio", "fclose", kd_fclose), CRTD("stdio", "fflush", kd_fflush),
    CRTD("stdio", "fputc", kd_fputc), CRTD("stdio", "fputs", kd_fputs),
    CRTD("stdio", "fputwc", kd_fputwc), CRTD("stdio", "fread", kd_fread),
    CRTD("stdio", "fwrite", kd_fwrite), CRTD("stdio", "getc", kd_getc),
    CRTD("stdio", "getwc", kd_getwc), CRTD("stdio", "putc", kd_putc),
    CRTD("stdio", "putwc", kd_putwc), CRTD("stdio", "setvbuf", kd_setvbuf),
    CRTD("stdio", "ungetc", kd_ungetc), CRTD("stdio", "ungetwc", kd_ungetwc),
    CRTD("stdio", "fopen", kd_fopen), CRTD("stdio", "fseek", kd_fseek),
    CRTD("stdio", "ftell", kd_ftell), CRTD("stdio", "_write", kd_write_fd),
    CRTD("stdio", "_read", kd_read_fd), CRTD("stdio", "_lseeki64", kd_lseeki64),
    CRTD("stdio", "_ftelli64", kd_ftelli64), CRTD("stdio", "_fseeki64", kd_fseeki64),
    CRTD("stdio", "_fileno", kd_fd_fileno),
    CRTD("string", "iswctype", kd_iswctype), CRTD("string", "_wcsicmp", kd_wcsicmp),
    CRTD("string", "strcoll", kd_strcoll_wrap), CRTD("string", "strnlen", kd_strnlen_wrap),
    CRTD("string", "strxfrm", kd_strxfrm_wrap), CRTD("string", "towlower", kd_towlower),
    CRTD("string", "towupper", kd_towupper), CRTD("string", "wcscmp", kd_wcscmp),
    CRTD("string", "wcscoll", kd_wcscoll), CRTD("string", "wcslen", kd_wcslen),
    CRTD("string", "wcsnlen", kd_wcsnlen), CRTD("string", "wcsxfrm", kd_wcsxfrm),
    CRTD("string", "wctype", kd_wctype), CRTD("string", "_strdup", kd_strdup_libc),
    CRTD("time", "strftime", kd_strftime), CRTD("time", "wcsftime", kd_wcsftime),
    CRTD("utility", "rand_s", kd_rand_s),
    {0}
};
