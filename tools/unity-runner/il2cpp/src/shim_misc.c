// Win32 shim, everything else: memory, heap, files, strings, locale, system, modules, misc DLLs.
#define _GNU_SOURCE
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <time.h>
#include <dirent.h>
#include <fnmatch.h>
#include <strings.h>
#include <malloc.h>
#include <ctype.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/random.h>
#include <sys/system_properties.h>
#include <android/log.h>
#include "shim.h"

static char g_root[512] = "/data/local/tmp/m1/game";
static char g_redir_from[256], g_redir_to[512];
void shim_set_root(const char* r) { strncpy(g_root, r, sizeof g_root - 1); }
const char* shim_root(void) { return g_root; }
void shim_set_redirect(const char* from, const char* to)
{
    g_redir_from[0] = g_redir_to[0] = 0;
    if (!from || !*from || !to || !*to) return;
    size_t n = strlen(from); if (n >= sizeof g_redir_from) n = sizeof g_redir_from - 1;
    for (size_t i = 0; i < n; i++) g_redir_from[i] = from[i] == '\\' ? '/' : from[i];
    while (n && g_redir_from[n - 1] == '/') n--;
    g_redir_from[n] = 0;
    size_t m = strlen(to); if (m >= sizeof g_redir_to) m = sizeof g_redir_to - 1;
    memcpy(g_redir_to, to, m);
    while (m && g_redir_to[m - 1] == '/') m--;
    g_redir_to[m] = 0;
}
static uint8_t* g_img; static size_t g_imgsz;
void shim_note_image(uint8_t* b, size_t s) { g_img = b; g_imgsz = s; }

// ---------------- strings ----------------
size_t wlen(const WCHAR16* s) { size_t n = 0; if (s) while (s[n]) n++; return n; }
char* w2u(const WCHAR16* s, long n)
{
    if (n < 0) n = (long)wlen(s);
    char* o = malloc(n * 3 + 1); size_t k = 0;
    for (long i = 0; i < n; i++)
    {
        u32 c = s[i];
        if (c >= 0xD800 && c < 0xDC00 && i + 1 < n) { c = 0x10000 + ((c - 0xD800) << 10) + (s[i + 1] - 0xDC00); i++; }
        if (c < 0x80) o[k++] = c;
        else if (c < 0x800) { o[k++] = 0xC0 | (c >> 6); o[k++] = 0x80 | (c & 63); }
        else if (c < 0x10000) { o[k++] = 0xE0 | (c >> 12); o[k++] = 0x80 | ((c >> 6) & 63); o[k++] = 0x80 | (c & 63); }
        else { o = realloc(o, n * 3 + 8); o[k++] = 0xF0 | (c >> 18); o[k++] = 0x80 | ((c >> 12) & 63); o[k++] = 0x80 | ((c >> 6) & 63); o[k++] = 0x80 | (c & 63); }
    }
    o[k] = 0; return o;
}
// decode UTF-8 (n bytes, or -1 = NUL-terminated incl. NUL); writes up to cap; returns count needed
static size_t u2w_n(const char* s, long n, WCHAR16* out, size_t cap)
{
    const unsigned char* p = (const unsigned char*)s;
    long len = n < 0 ? (long)strlen(s) + 1 : n;
    size_t k = 0;
    for (long i = 0; i < len;)
    {
        u32 c = p[i++];
        if (c >= 0xF0 && i + 2 < len + 1) { c = ((c & 7) << 18) | ((p[i] & 63) << 12) | ((p[i + 1] & 63) << 6) | (p[i + 2] & 63); i += 3; }
        else if (c >= 0xE0) { c = ((c & 15) << 12) | ((p[i] & 63) << 6) | (p[i + 1] & 63); i += 2; }
        else if (c >= 0xC0) { c = ((c & 31) << 6) | (p[i] & 63); i += 1; }
        if (c >= 0x10000) { c -= 0x10000; if (out && k < cap) out[k] = 0xD800 + (c >> 10); k++; c = 0xDC00 + (c & 1023); }
        if (out && k < cap) out[k] = c;
        k++;
    }
    return k;
}
size_t u2w(const char* s, WCHAR16* out, size_t cap) { size_t n = u2w_n(s, -1, out, cap); return n ? n - 1 : 0; }
WCHAR16* u2w_dup(const char* s) { size_t n = u2w_n(s, -1, NULL, 0); WCHAR16* w = malloc(n * 2); u2w_n(s, -1, w, n); return w; }

char* map_path(const WCHAR16* wp)
{
    char* u = w2u(wp, -1);
    for (char* c = u; *c; c++) if (*c == '\\') *c = '/';
    const char* p = u;
    if (!strncmp(p, "//?/", 4)) p += 4;
    char* out;
    if (g_redir_from[0]) {
        size_t fl = strlen(g_redir_from);
        if (!strncasecmp(p, g_redir_from, fl) && (p[fl] == 0 || p[fl] == '/')) {
            const char* rest = p + fl;
            while (*rest == '/') rest++;
            size_t need = strlen(g_redir_to) + (*rest ? strlen(rest) + 2 : 1);
            out = malloc(need);
            if (out) {
                if (*rest) snprintf(out, need, "%s/%s", g_redir_to, rest);
                else snprintf(out, need, "%s", g_redir_to);
            }
            free(u);
            return out;
        }
    }
    // .NET's Windows path rules turn an Android path from the engine (persistentDataPath: /storage/emulated/0/...)
    // into C:\storage\...; those stay real Android paths instead of landing under the game folder.
    if (isalpha((unsigned char)p[0]) && p[1] == ':' &&
        (!strncmp(p + 2, "/storage/", 9) || !strncmp(p + 2, "/data/", 6) || !strncmp(p + 2, "/sdcard/", 8) || !strncmp(p + 2, "/mnt/", 5)))
        out = strdup(p + 2);
    else if (isalpha((unsigned char)p[0]) && p[1] == ':') { out = malloc(strlen(g_root) + strlen(p) + 2); sprintf(out, "%s%s%s", g_root, p[2] == '/' ? "" : "/", p + 2); }
    else out = strdup(p);
    free(u);
    return out;
}
static WCHAR16* wcopy_out(const char* s, u64 buf, u64 cap, u64* needed)
{
    size_t n = u2w(s, NULL, 0);
    *needed = n;
    if (buf && cap > n) { u2w(s, (WCHAR16*)buf, cap); ((WCHAR16*)buf)[n] = 0; }
    return (WCHAR16*)buf;
}

// ---------------- virtual memory ----------------
#define MEM_COMMIT 0x1000
#define MEM_RESERVE 0x2000
#define MEM_DECOMMIT 0x4000
#define MEM_RELEASE 0x8000
static int prot_of(u32 p)
{
    switch (p & 0xFF)
    {
    case 0x01: return PROT_NONE;
    case 0x02: return PROT_READ;
    case 0x04: case 0x08: return PROT_READ | PROT_WRITE;
    case 0x10: return PROT_EXEC;
    case 0x20: return PROT_READ | PROT_EXEC;
    case 0x40: case 0x80: return PROT_READ | PROT_WRITE | PROT_EXEC;
    default: return PROT_READ | PROT_WRITE;
    }
}
static u32 winprot(int p)
{
    if (p & PROT_EXEC) return (p & PROT_WRITE) ? 0x40 : 0x20;
    if (p & PROT_WRITE) return 0x04;
    if (p & PROT_READ) return 0x02;
    return 0x01;
}
// thread stack blocks (append-only; read lock-free by VirtualQuery during stop-the-world)
static struct { u64 lo, hi; int told; } stacks[1024];
static int n_stacks, n_stacks_claimed;
// The lowest page of every stack is made inaccessible, as on Windows. The GC finds a stack's lower end by walking
// down with VirtualQuery until a page isn't read/write; without the guard it walked on into whatever the kernel
// had mapped right below, and later crashed scanning that when it was gone.
void shim_note_stack(void* lo, void* hi)
{
    if (!lo) return;
    mprotect(lo, 4096, PROT_NONE);
    int i = __atomic_fetch_add(&n_stacks_claimed, 1, __ATOMIC_ACQ_REL);
    if (i >= 1024) return;
    stacks[i].lo = (u64)lo; stacks[i].hi = (u64)hi;
    while (__atomic_load_n(&n_stacks, __ATOMIC_ACQUIRE) != i) sched_yield();   // publish in order
    __atomic_store_n(&n_stacks, i + 1, __ATOMIC_RELEASE);
}
// For a crash report: the thread stack with the lowest top above [a].
int shim_stack_above(u64 a, u64* lo, u64* hi)
{
    int n = __atomic_load_n(&n_stacks, __ATOMIC_ACQUIRE), best = -1;
    for (int i = 0; i < n; i++) if (stacks[i].hi > a && (best < 0 || stacks[i].hi < stacks[best].hi)) best = i;
    if (best >= 0) { *lo = stacks[best].lo; *hi = stacks[best].hi; }
    return best;
}

// reservations made through VirtualAlloc: base -> size (open addressing, spinlock)
#define VA_SLOTS 65536
static struct { u64 base, size; } va_tab[VA_SLOTS];
static volatile int va_lock;
static void va_spin(void) { while (__atomic_exchange_n(&va_lock, 1, __ATOMIC_ACQUIRE)) sched_yield(); }
static void va_unspin(void) { __atomic_store_n(&va_lock, 0, __ATOMIC_RELEASE); }
static void va_track(u64 base, u64 size)
{
    va_spin();
    for (u32 i = (u32)(base >> 12) % VA_SLOTS, k = 0; k < VA_SLOTS; i = (i + 1) % VA_SLOTS, k++)
        if (va_tab[i].base == 0 || va_tab[i].base == 1) { va_tab[i].base = base; va_tab[i].size = size; break; }
    va_unspin();
}
static u64 va_untrack(u64 base)
{
    u64 n = 0;
    va_spin();
    for (u32 i = (u32)(base >> 12) % VA_SLOTS, k = 0; k < VA_SLOTS && va_tab[i].base; i = (i + 1) % VA_SLOTS, k++)
        if (va_tab[i].base == base) { n = va_tab[i].size; va_tab[i].base = 1; break; }   // 1 = tombstone
    va_unspin();
    return n;
}
W(VirtualAlloc)(u64 addr, u64 size, u64 type, u64 prot)
{
    int pp = prot_of((u32)prot);
    size = (size + 4095) & ~4095ull;
    void* r;
    if (addr && (type & MEM_COMMIT) && !(type & MEM_RESERVE))
    {
        u64 a = addr & ~4095ull;
        if (mprotect((void*)a, size + (addr - a), pp)) { set_last_error(487); return 0; }
        r = (void*)addr;
    }
    else
    {
        int p2 = (type & MEM_COMMIT) ? pp : PROT_NONE;
        r = mmap((void*)addr, size, p2, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
        if (r == MAP_FAILED) { set_last_error(8); return 0; }
        if (addr && r != (void*)addr) { munmap(r, size); set_last_error(487); return 0; }
        va_track((u64)r, size);
    }
    if (pp & PROT_EXEC) bx_register_code(r, size, pp);
    return (u64)r;
}
W(VirtualFree)(u64 addr, u64 size, u64 type)
{
    if (type & MEM_RELEASE)
    {
        // size is 0 for release: use the size recorded at reservation (the kernel may merge
        // neighbouring mappings into one /proc/self/maps line, so that can't be trusted)
        u64 n = va_untrack(addr);
        if (n) munmap((void*)addr, n);
        else fprintf(stderr, "[shim] VirtualFree(%p, RELEASE) of an unknown block\n", (void*)addr);
        return n != 0;
    }
    if (type & MEM_DECOMMIT) { madvise((void*)addr, size, MADV_DONTNEED); mprotect((void*)addr, size, PROT_NONE); }
    return 1;
}
W(VirtualQuery)(u64 addr, u64 out, u64 len)
{
    // MEMORY_BASIC_INFORMATION: Base, AllocBase, AllocProtect(4)+pad, RegionSize, State, Protect, Type
    // No malloc/stdio: the GC calls this while other threads are stopped (one may hold the malloc lock).
    u64 prev_end = 0x10000, prev_base = 0, rbase = 0, rend = 0; int found = 0, pr = 0, prev_rw = 0;
    int fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    char buf[8192]; size_t have = 0; int eof = 0, done = 0;
    while (fd >= 0 && !done)
    {
        if (!eof && have < sizeof buf)
        {
            ssize_t r = read(fd, buf + have, sizeof buf - have);
            if (r <= 0) eof = 1; else have += r;
        }
        char* nl = memchr(buf, '\n', have);
        if (!nl) { if (eof) break; if (have == sizeof buf) have = 0; continue; }
        // parse "start-end perms ..."
        const char* p = buf; u64 a = 0, b = 0;
        while (isxdigit((unsigned char)*p)) { a = a * 16 + (isdigit((unsigned char)*p) ? *p - '0' : (*p | 32) - 'a' + 10); p++; }
        if (*p == '-') p++;
        while (isxdigit((unsigned char)*p)) { b = b * 16 + (isdigit((unsigned char)*p) ? *p - '0' : (*p | 32) - 'a' + 10); p++; }
        if (*p == ' ') p++;
        if (addr < a) { rbase = prev_end > addr ? addr : prev_end; rend = a; found = 0; done = 1; }
        else if (addr < b) { rbase = a; rend = b; found = 1; pr = (p[0] == 'r' ? PROT_READ : 0) | (p[1] == 'w' ? PROT_WRITE : 0) | (p[2] == 'x' ? PROT_EXEC : 0); done = 1; }
        else { prev_base = a; prev_end = b; prev_rw = p[0] == 'r' && p[1] == 'w'; }
        size_t used = nl + 1 - buf;
        memmove(buf, nl + 1, have - used); have -= used;
    }
    if (fd >= 0) close(fd);
    // the kernel merges neighbouring mappings with equal permissions into one maps line; a thread
    // stack must not look larger than its block (the GC takes the region end as the stack top)
    u64 alloc_base = rbase;
    int nst = __atomic_load_n(&n_stacks, __ATOMIC_ACQUIRE);
    for (int i = 0; i < nst; i++)
        if (addr >= stacks[i].lo && addr < stacks[i].hi)
        {
            if (rbase < stacks[i].lo) rbase = stacks[i].lo;
            if (rend > stacks[i].hi) rend = stacks[i].hi;
            alloc_base = stacks[i].lo;
            break;
        }
    for (int i = 0; i < nst && found && !pr && prev_rw && prev_end == rbase; i++)
        if (addr - stacks[i].lo < 4096 && !stacks[i].told)
        {
            // write() only: other threads are stopped here and may hold the stdio or log lock
            stacks[i].told = 1;
            char t[160]; int k = snprintf(t, sizeof t, "[shim] the guard page kept the GC from scanning %llu KB below the stack at %llx\n",
                (unsigned long long)((prev_end - prev_base) >> 10), (unsigned long long)stacks[i].lo);
            if (k > 0) (void)!write(2, t, (size_t)k);
            break;
        }
    if (!rend) { rbase = addr & ~4095ull; rend = 0x8000000000ull; }
    uint8_t* m = (uint8_t*)out; memset(m, 0, 48);
    u64 base = addr & ~4095ull;
    *(u64*)(m + 0) = base;
    *(u64*)(m + 24) = rend - base;
    if (found)
    {
        int img = g_img && base >= (u64)g_img && base < (u64)g_img + g_imgsz;
        *(u64*)(m + 8) = img ? (u64)g_img : alloc_base;
        *(u32*)(m + 16) = winprot(pr);
        *(u32*)(m + 32) = pr ? MEM_COMMIT : MEM_RESERVE;
        *(u32*)(m + 36) = pr ? winprot(pr) : 0;
        *(u32*)(m + 40) = img ? 0x1000000 : 0x20000;
    }
    else *(u32*)(m + 32) = 0x10000;   // MEM_FREE
    return 48;
}

// ---------------- heap ----------------
W(GetProcessHeap)(void) { return 0x5EA9; }
W(HeapAlloc)(u64 h, u64 flags, u64 n) { return (u64)((flags & 8) ? calloc(1, n ? n : 1) : malloc(n ? n : 1)); }
W(HeapFree)(u64 h, u64 flags, u64 p) { free((void*)p); return 1; }
W(HeapReAlloc)(u64 h, u64 flags, u64 p, u64 n)
{
    size_t old = malloc_usable_size((void*)p);
    void* r = realloc((void*)p, n ? n : 1);
    if (r && (flags & 8) && n > old) memset((char*)r + old, 0, n - old);
    return (u64)r;
}
W(HeapSize)(u64 h, u64 flags, u64 p) { return malloc_usable_size((void*)p); }
W(HeapQueryInformation)(u64 h, u64 cls, u64 info, u64 len, u64 ret) { if (info && len >= 4) *(u32*)info = 2; return 1; }
W(GlobalAlloc)(u64 flags, u64 n) { return (u64)calloc(1, n ? n : 1); }
W(GlobalFree)(u64 p) { free((void*)p); return 0; }
W(CoTaskMemAlloc)(u64 n) { return (u64)malloc(n ? n : 1); }
W(CoTaskMemFree)(u64 p) { free((void*)p); return 0; }

// ---------------- files ----------------
static u64 std_h[3];
static u64 std_handle(int fd) { if (!std_h[fd]) { std_h[fd] = h_new(H_FILE); h_get(std_h[fd])->fd = fd; h_get(std_h[fd])->refs = 1 << 30; } return std_h[fd]; }
W(GetStdHandle)(u64 n) { int k = (int)(int32_t)n; return k == -10 ? std_handle(0) : k == -11 ? std_handle(1) : k == -12 ? std_handle(2) : INVALID_HANDLE; }
W(SetStdHandle)(u64 n, u64 h) { return 1; }
static void errno_to_last(void) { set_last_error(errno == ENOENT ? ERROR_FILE_NOT_FOUND : errno == ENOTDIR ? ERROR_PATH_NOT_FOUND : errno == EEXIST ? 80 : errno == EACCES ? 5 : 31); }
static int hfd(u64 h) { hobj_t* o = h_get(h); return o && o->type == H_FILE ? o->fd : -1; }
static int shim_log_on(void)
{
    static int on = -1;
    if (on < 0) { char v[PROP_VALUE_MAX]; on = __system_property_get("debug.porthub.shim.log", v) > 0 && v[0] == '1'; }
    return on;
}
// Diagnostico de I/O de Hades (solo medicion y prefetch experimental; apagado por defecto):
// debug.porthub.hades.io=1 registra lecturas lentas/grandes; debug.porthub.hades.prefetch=N
// (1=willneed al abrir .pkg, 3=ademas readahead en lecturas grandes, 4=ademas madvise en mapas).
static int io_diag_on(void)
{
    static int on = -1;
    if (on < 0) { char v[PROP_VALUE_MAX]; on = __system_property_get("debug.porthub.hades.io", v) > 0 && v[0] == '1'; }
    return on;
}
static int io_prefetch_mode(void)
{
    static int mode = -1;
    if (mode < 0) { char v[PROP_VALUE_MAX]; mode = __system_property_get("debug.porthub.hades.prefetch", v) > 0 ? atoi(v) : 0; }
    return mode;
}
static long long io_mono_ns(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (long long)t.tv_sec * 1000000000LL + t.tv_nsec; }
static void io_fd_desc(int fd, char* buf, size_t cap)
{
    char linkp[64];
    snprintf(linkp, sizeof linkp, "/proc/self/fd/%d", fd);
    ssize_t r = readlink(linkp, buf, cap - 1);
    if (r < 0) { snprintf(buf, cap, "fd=%d", fd); return; }
    buf[r] = 0;
    const char* tail = strstr(buf, "/Content/");
    if (tail) { memmove(buf, tail + 1, strlen(tail)); }
}

W(CreateFileW)(u64 name, u64 access, u64 share, u64 sa, u64 disp, u64 flags, u64 tmpl)
{
    char* p = map_path((WCHAR16*)name);
    int rd = (access & 0x80000000) || (access & 1), wr = (access & 0x40000000) || (access & 2) || (access & 4);
    int of = (rd && wr) ? O_RDWR : wr ? O_WRONLY : O_RDONLY;
    switch ((u32)disp) { case 1: of |= O_CREAT | O_EXCL; break; case 2: of |= O_CREAT | O_TRUNC; break; case 4: of |= O_CREAT; break; case 5: of |= O_TRUNC; break; }
    struct stat st;
    int isdir = stat(p, &st) == 0 && S_ISDIR(st.st_mode);
    int fd = isdir ? open(p, O_RDONLY | O_DIRECTORY) : open(p, of | O_CLOEXEC, 0644);
    if (fd < 0) { errno_to_last(); fprintf(stderr, "[shim] CreateFileW %s failed (%s)\n", p, strerror(errno)); free(p); return INVALID_HANDLE; }
    if (shim_log_on()) fprintf(stderr, "[shim] CreateFileW %s -> fd %d\n", p, fd);
    if (io_prefetch_mode() >= 1 && strstr(p, ".pkg")) {
        struct stat pst;
        if (fstat(fd, &pst) == 0 && pst.st_size >= (4 << 20)) {
            posix_fadvise(fd, 0, 0, POSIX_FADV_WILLNEED);
            if (io_prefetch_mode() >= 3) posix_fadvise(fd, 0, 0, POSIX_FADV_SEQUENTIAL);
        }
    }
    free(p);
    u64 h = h_new(H_FILE); h_get(h)->fd = fd;
    set_last_error(((u32)disp == 2 || (u32)disp == 4) && 0 ? ERROR_ALREADY_EXISTS : 0);
    return h;
}
W(ReadFile)(u64 h, u64 buf, u64 n, u64 got, u64 ov)
{
    int fd = hfd(h);
    long long t0 = io_diag_on() ? io_mono_ns() : 0;
    ssize_t r = read(fd, (void*)buf, (u32)n);
    if (io_diag_on()) {
        double ms = (io_mono_ns() - t0) / 1e6;
        if (ms >= 5.0 || n >= (2u << 20)) {
            char desc[256]; io_fd_desc(fd, desc, sizeof desc);
            long long off = (long long)lseek(fd, 0, SEEK_CUR) - (r > 0 ? r : 0);
            __android_log_print(ANDROID_LOG_INFO, "hades_io", "READ %s off=%lld n=%u r=%zd %.2fms", desc, off, (u32)n, r, ms);
        }
    }
    if (io_prefetch_mode() >= 3 && r > 0 && n >= (1u << 20)) {
        off_t cur = lseek(fd, 0, SEEK_CUR);
        if (cur >= 0) posix_fadvise(fd, cur, 16 << 20, POSIX_FADV_WILLNEED);
    }
    if (got) *(u32*)got = r < 0 ? 0 : (u32)r;
    if (r < 0) { errno_to_last(); return 0; }
    return 1;
}
W(WriteFile)(u64 h, u64 buf, u64 n, u64 put, u64 ov)
{
    ssize_t r = write(hfd(h), (void*)buf, (u32)n);
    if (put) *(u32*)put = r < 0 ? 0 : (u32)r;
    return r >= 0;
}
W(SetFilePointerEx)(u64 h, u64 dist, u64 newp, u64 method)
{
    off_t r = lseek(hfd(h), (off_t)dist, (int)method);
    if (r < 0) { errno_to_last(); return 0; }
    if (newp) *(int64_t*)newp = r;
    return 1;
}
W(SetFilePointer)(u64 h, u64 lo, u64 hip, u64 method)
{
    int64_t d = (int32_t)lo; if (hip) d = ((int64_t)*(int32_t*)hip << 32) | (u32)lo;
    off_t r = lseek(hfd(h), d, (int)method);
    if (hip) *(int32_t*)hip = (int32_t)(r >> 32);
    return (u32)r;
}
W(GetFileSizeEx)(u64 h, u64 out) { struct stat st; if (fstat(hfd(h), &st)) return 0; *(int64_t*)out = st.st_size; return 1; }
W(GetFileType)(u64 h) { int fd = hfd(h); if (fd < 0) return 0; struct stat st; fstat(fd, &st); return S_ISREG(st.st_mode) || S_ISDIR(st.st_mode) ? 1 : S_ISCHR(st.st_mode) ? 2 : 3; }
W(FlushFileBuffers)(u64 h) { fsync(hfd(h)); return 1; }
W(SetEndOfFile)(u64 h) { int fd = hfd(h); off_t p = lseek(fd, 0, SEEK_CUR); return ftruncate(fd, p) == 0; }
static u64 unix_to_filetime(time_t t, long ns) { return ((u64)t + 11644473600ull) * 10000000ull + ns / 100; }
static void fill_attr(const struct stat* st, uint8_t* d)   // WIN32_FILE_ATTRIBUTE_DATA (36 bytes)
{
    *(u32*)d = S_ISDIR(st->st_mode) ? 0x10 : 0x80;
    u64 c = unix_to_filetime(st->st_ctime, 0), a = unix_to_filetime(st->st_atime, 0), m = unix_to_filetime(st->st_mtime, 0);
    memcpy(d + 4, &c, 8); memcpy(d + 12, &a, 8); memcpy(d + 20, &m, 8);
    *(u32*)(d + 28) = (u32)((u64)st->st_size >> 32); *(u32*)(d + 32) = (u32)st->st_size;
}
W(GetFileAttributesExW)(u64 name, u64 level, u64 out)
{
    char* p = map_path((WCHAR16*)name); struct stat st;
    int r = stat(p, &st);
    if (r) { errno_to_last(); free(p); return 0; }
    free(p); fill_attr(&st, (uint8_t*)out); return 1;
}
W(GetFileInformationByHandleEx)(u64 h, u64 cls, u64 out, u64 len)
{
    struct stat st; if (fstat(hfd(h), &st)) return 0;
    if (cls == 0) // FileBasicInfo: 4 times + attributes
    {
        uint8_t* d = (uint8_t*)out; memset(d, 0, len);
        u64 c = unix_to_filetime(st.st_ctime, 0), m = unix_to_filetime(st.st_mtime, 0);
        memcpy(d, &c, 8); memcpy(d + 8, &m, 8); memcpy(d + 16, &m, 8); memcpy(d + 24, &c, 8);
        *(u32*)(d + 32) = S_ISDIR(st.st_mode) ? 0x10 : 0x80; return 1;
    }
    if (cls == 1) // FileStandardInfo
    {
        uint8_t* d = (uint8_t*)out; memset(d, 0, len);
        *(int64_t*)d = (st.st_size + 4095) & ~4095; *(int64_t*)(d + 8) = st.st_size; *(u32*)(d + 16) = 1; d[21] = S_ISDIR(st.st_mode);
        return 1;
    }
    set_last_error(ERROR_NOT_SUPPORTED); return 0;
}
W(GetFullPathNameW)(u64 name, u64 cap, u64 buf, u64 filepart)
{
    cap = (u32)cap;
    size_t n = wlen((WCHAR16*)name);
    if (filepart) *(u64*)filepart = 0;
    if (cap <= n) return n + 1;
    memcpy((void*)buf, (void*)name, (n + 1) * 2);
    return n;
}
W(DeleteFileW)(u64 name) { char* p = map_path((WCHAR16*)name); int r = unlink(p); if (r) errno_to_last(); free(p); return r == 0; }
W(CreateDirectoryW)(u64 name, u64 sa) { char* p = map_path((WCHAR16*)name); int r = mkdir(p, 0755); if (r) { if (errno == EEXIST) set_last_error(ERROR_ALREADY_EXISTS); else errno_to_last(); } free(p); return r == 0; }
W(RemoveDirectoryW)(u64 name) { char* p = map_path((WCHAR16*)name); int r = rmdir(p); if (r) errno_to_last(); free(p); return r == 0; }
W(GetCurrentDirectoryW)(u64 cap, u64 buf) { cap = (u32)cap; u64 need; wcopy_out("C:\\", buf, cap, &need); return cap > need ? need : need + 1; }

// WIN32_FIND_DATAW: attrs(4) ctime(8) atime(8) mtime(8) sizeHi(4) sizeLo(4) res0 res1 name[260] alt[14]
static int find_next(hobj_t* o, uint8_t* fd)
{
    struct dirent* e;
    while ((e = readdir((DIR*)o->dir)))
    {
        if (fnmatch(o->pattern, e->d_name, FNM_CASEFOLD)) continue;
        char full[1024]; snprintf(full, sizeof full, "%s/%s", o->dirpath, e->d_name);
        struct stat st; if (stat(full, &st)) continue;
        memset(fd, 0, 592);
        uint8_t a[36]; fill_attr(&st, a);
        memcpy(fd, a, 36);
        u2w(e->d_name, (WCHAR16*)(fd + 44), 259);
        return 1;
    }
    return 0;
}
W(FindFirstFileExW)(u64 name, u64 level, u64 data, u64 op, u64 filter, u64 flags)
{
    char* p = map_path((WCHAR16*)name);
    char* slash = strrchr(p, '/');
    char* pat = strdup(slash ? slash + 1 : p);
    if (slash) *slash = 0;
    DIR* d = opendir(slash ? p : ".");
    if (!d) { errno_to_last(); free(p); free(pat); return INVALID_HANDLE; }
    u64 h = h_new(H_FIND); hobj_t* o = h_get(h);
    o->dir = d; o->pattern = pat; o->dirpath = p;
    if (!strcmp(pat, "*.*")) strcpy(pat, "*");
    if (!find_next(o, (uint8_t*)data)) { closedir(d); h_close(h); set_last_error(ERROR_FILE_NOT_FOUND); return INVALID_HANDLE; }
    return h;
}
W(FindNextFileW)(u64 h, u64 data) { hobj_t* o = h_get(h); if (!o || !find_next(o, (uint8_t*)data)) { set_last_error(ERROR_NO_MORE_FILES); return 0; } return 1; }
W(FindClose)(u64 h) { hobj_t* o = h_get(h); if (o) { closedir((DIR*)o->dir); free(o->pattern); free(o->dirpath); h_close(h); } return 1; }

// file mappings
static struct view { void* p; size_t n; } views[256];
W(CreateFileMappingW)(u64 hf, u64 sa, u64 prot, u64 szhi, u64 szlo, u64 name)
{
    int fd = hfd(hf);
    u64 h = h_new(H_MAPPING); hobj_t* o = h_get(h);
    o->fd = fd >= 0 ? dup(fd) : -1;
    o->size = ((u64)(u32)szhi << 32) | (u32)szlo;
    o->count = (long)prot;
    return h;
}
W(OpenFileMappingW)(u64 a, u64 i, u64 name) { set_last_error(ERROR_FILE_NOT_FOUND); return 0; }
W(MapViewOfFile)(u64 hm, u64 access, u64 offhi, u64 offlo, u64 n)
{
    hobj_t* o = h_get(hm); if (!o) return 0;
    u64 off = ((u64)(u32)offhi << 32) | (u32)offlo;
    if (!n) { struct stat st; n = (o->fd >= 0 && !fstat(o->fd, &st)) ? st.st_size - off : o->size; }
    int prot = (access & 2) ? PROT_READ | PROT_WRITE : PROT_READ;
    int fl = (access & 1) ? MAP_PRIVATE : MAP_SHARED;   // FILE_MAP_COPY
    void* p = o->fd >= 0 ? mmap(NULL, n, prot, fl, o->fd, off) : mmap(NULL, n, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED) { set_last_error(8); return 0; }
    if (io_diag_on() && n >= (1u << 20)) {
        char desc[256]; io_fd_desc(o->fd, desc, sizeof desc);
        __android_log_print(ANDROID_LOG_INFO, "hades_io", "MAP %s off=%llu n=%llu", desc, (unsigned long long)off, (unsigned long long)n);
    }
    if (io_prefetch_mode() >= 4) madvise(p, n, MADV_WILLNEED);
    for (int i = 0; i < 256; i++) if (!views[i].p) { views[i].p = p; views[i].n = n; break; }
    return (u64)p;
}
W(UnmapViewOfFile)(u64 p)
{
    for (int i = 0; i < 256; i++) if (views[i].p == (void*)p) { munmap(views[i].p, views[i].n); views[i].p = NULL; return 1; }
    return 0;
}
W(GetOverlappedResult)(u64 h, u64 ov, u64 n, u64 wait) { set_last_error(ERROR_NOT_SUPPORTED); return 0; }

// console
W(GetConsoleMode)(u64 h, u64 mode) { return 0; }
W(GetConsoleOutputCP)(void) { return 65001; }
W(WriteConsoleW)(u64 h, u64 buf, u64 n, u64 put, u64 r) { char* s = w2u((WCHAR16*)buf, (long)(u32)n); fputs(s, stderr); free(s); if (put) *(u32*)put = (u32)n; return 1; }
W(ReadConsoleW)(u64 h, u64 buf, u64 n, u64 got, u64 c) { if (got) *(u32*)got = 0; return 0; }

// ---------------- time ----------------
W(QueryPerformanceCounter)(u64 out) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); *(int64_t*)out = t.tv_sec * 10000000ll + t.tv_nsec / 100; return 1; }
W(QueryPerformanceFrequency)(u64 out) { *(int64_t*)out = 10000000; return 1; }
W(GetSystemTimeAsFileTime)(u64 out) { struct timespec t; clock_gettime(CLOCK_REALTIME, &t); *(u64*)out = unix_to_filetime(t.tv_sec, t.tv_nsec); return 0; }
W(GetSystemTimes)(u64 idle, u64 kern, u64 user) { if (idle) *(u64*)idle = 0; if (kern) *(u64*)kern = 0; if (user) *(u64*)user = 0; return 1; }
W(GetTimeZoneInformation)(u64 tzi) { memset((void*)tzi, 0, 172); return 0; }
W(GetDynamicTimeZoneInformation)(u64 tzi) { memset((void*)tzi, 0, 432); return 0; }

// ---------------- system ----------------
static void fill_sysinfo(uint8_t* s)
{
    memset(s, 0, 48);
    *(uint16_t*)s = 9;                    // PROCESSOR_ARCHITECTURE_AMD64
    *(u32*)(s + 4) = 4096;
    *(u64*)(s + 8) = 0x10000; *(u64*)(s + 16) = 0x7FFFFEFFFFull;
    *(u64*)(s + 24) = 0xFF; *(u32*)(s + 32) = 8; *(u32*)(s + 36) = 8664; *(u32*)(s + 40) = 65536;
    *(uint16_t*)(s + 44) = 6; *(uint16_t*)(s + 46) = 0x9E0A;
}
W(GetSystemInfo)(u64 s) { fill_sysinfo((uint8_t*)s); return 0; }
W(GetNativeSystemInfo)(u64 s) { fill_sysinfo((uint8_t*)s); return 0; }
W(GetVersionExW)(u64 v) { uint8_t* p = (uint8_t*)v; *(u32*)(p + 4) = 10; *(u32*)(p + 8) = 0; *(u32*)(p + 12) = 19041; *(u32*)(p + 16) = 2; return 1; }
W(IsProcessorFeaturePresent)(u64 f) { f = (u32)f; return f == 6 || f == 10 || f == 13 || f == 17 || f == 23 || f == 36 || f == 37 || f == 38; }
W(IsDebuggerPresent)(void) { return 0; }
W(GetStartupInfoW)(u64 si) { memset((void*)si, 0, 104); *(u32*)si = 104; return 0; }
W(ExitProcess)(u64 code) { fprintf(stderr, "[shim] ExitProcess(%u)\n", (u32)code); fflush(NULL); _exit((int)code); }
W(TerminateProcess)(u64 h, u64 code) { fprintf(stderr, "[shim] TerminateProcess(%u)\n", (u32)code); fflush(NULL); _exit((int)code); }
W(EncodePointer)(u64 p) { return p; }
W(DecodePointer)(u64 p) { return p; }
W(InitializeSListHead)(u64 p) { memset((void*)p, 0, 16); return 0; }
W(InterlockedFlushSList)(u64 p) { u64 first = *(u64*)(p + 8) & ~15ull; memset((void*)p, 0, 16); return first; }
W(FormatMessageW)(u64 fl, u64 src, u64 id, u64 lang, u64 buf, u64 n, u64 args) { return 0; }

// environment / command line
static WCHAR16* g_cmdw; static char g_cmda[160] = "C:\\Game.exe";
// the game's exe name (<data folder> minus _Data, plus .exe): its command line and module path
void shim_set_exe(const char* name) { snprintf(g_cmda, sizeof g_cmda, "C:\\%s", name); }
W(GetCommandLineW)(void) { if (!g_cmdw) g_cmdw = u2w_dup(g_cmda); return (u64)g_cmdw; }
W(GetCommandLineA)(void) { return (u64)g_cmda; }
W(GetEnvironmentStringsW)(void) { static WCHAR16 env[] = {'A', '=', 'B', 0, 0}; return (u64)env; }
W(FreeEnvironmentStringsW)(u64 p) { return 1; }
W(GetEnvironmentVariableW)(u64 name, u64 buf, u64 n) { set_last_error(ERROR_ENVVAR_NOT_FOUND); return 0; }
W(SetEnvironmentVariableW)(u64 name, u64 val) { return 1; }

// ---------------- modules ----------------
W(GetModuleHandleW)(u64 name)
{
    if (!name) return (u64)g_img;
    char* n = w2u((WCHAR16*)name, -1);
    u64 r = strcasestr(n, "gameassembly") ? (u64)g_img : strcasestr(n, "kernel32") ? 0x7FFE0000ull : 0;
    if (!r) fprintf(stderr, "[shim] GetModuleHandleW(%s) -> NULL\n", n);
    free(n);
    if (!r) set_last_error(126);
    return r;
}
W(GetModuleHandleExW)(u64 flags, u64 name, u64 out)
{
    u64 r = (flags & 4) ? ((name >= (u64)g_img && name < (u64)g_img + g_imgsz) ? (u64)g_img : 0) : GetModuleHandleW(name);
    *(u64*)out = r;
    return r != 0;
}
W(GetModuleFileNameW)(u64 mod, u64 buf, u64 n)
{
    n = (u32)n;
    const char* p = (!mod) ? g_cmda : "C:\\GameAssembly.dll";
    u64 need; wcopy_out(p, buf, n, &need);
    if (n <= need) { set_last_error(ERROR_INSUFFICIENT_BUFFER); return n; }
    return need;
}
static void* dyn_proc(const char* name);
u64 (*shim_dll_hook)(const char* name);
int shim_trace_mb;
u64 (*shim_proc_hook)(u64 mod, const char* name);
W(GetProcAddress)(u64 mod, u64 name)
{
    if (name < 0x10000) return 0;
    if (shim_proc_hook) { u64 h = shim_proc_hook(mod, (const char*)name); if (h) return h; }
    void* r = dyn_proc((const char*)name);
    if (!r) { set_last_error(127); fprintf(stderr, "[shim] GetProcAddress(%s) -> NULL\n", (const char*)name); }
    return (u64)r;
}
W(LoadLibraryW)(u64 name)
{
    char* n = w2u((WCHAR16*)name, -1);
    u64 h = shim_dll_hook ? shim_dll_hook(n) : 0;
    if (h) { free(n); return h; }
    const uint8_t* b = (const uint8_t*)name; char hx[80];
    for (int i = 0; i < 32; i++) sprintf(hx + 2 * i, "%02x", b[i]);
    u64 p0 = *(u64*)name; char* n2 = NULL;
    if (p0 > 0x10000 && p0 < 0x0000800000000000ull) { n2 = w2u((WCHAR16*)p0, -1); char* n3 = strndup((char*)p0, 40); fprintf(stderr, "[shim]   *name as wide: %s / narrow: %s\n", n2, n3); free(n3); }
    free(n2);
    fprintf(stderr, "[shim] LoadLibraryW(%s) -> NULL (M1) [%s]\n", n, hx); free(n); set_last_error(126); return 0;
}
W(LoadLibraryExW)(u64 name, u64 f, u64 fl) { return LoadLibraryW(name); }
W(FreeLibrary)(u64 m) { return 1; }

// ---------------- locale / code pages ----------------
W(GetACP)(void) { return 65001; }
W(GetOEMCP)(void) { return 65001; }
W(IsValidCodePage)(u64 cp) { return 1; }
W(GetCPInfo)(u64 cp, u64 info) { cp = (u32)cp; uint8_t* p = (uint8_t*)info; memset(p, 0, 20); *(u32*)p = ((u32)cp == 65001) ? 4 : 1; p[4] = '?'; return 1; }
W(MultiByteToWideChar)(u64 cp, u64 fl, u64 src, u64 n, u64 dst, u64 cap)
{
    cap = (u32)cap;
    long len = (int32_t)n;
    size_t need = u2w_n((const char*)src, len, NULL, 0);
    if (shim_trace_mb) fprintf(stderr, "[shim] MultiByteToWideChar(cp %u fl %x src '%.40s' n %ld dst %llx cap %llu) -> %zu\n", (unsigned)cp, (unsigned)fl, (const char*)src, len, (unsigned long long)dst, (unsigned long long)cap, need);
    if (!cap) return need;
    if (cap < need) { set_last_error(ERROR_INSUFFICIENT_BUFFER); return 0; }
    u2w_n((const char*)src, len, (WCHAR16*)dst, cap);
    return need;
}
W(WideCharToMultiByte)(u64 cp, u64 fl, u64 src, u64 n, u64 dst, u64 cap, u64 def, u64 used)
{
    cap = (u32)cap;
    long len = (int32_t)n;
    if (getenv("M1_TRACE_W2M")) fprintf(stderr, "[shim] W2MB cp=%llu fl=%llx src=%p n=%ld dst=%p cap=%llu def=%p used=%p\n", (unsigned long long)cp, (unsigned long long)fl, (void*)src, len, (void*)dst, (unsigned long long)cap, (void*)def, (void*)used);
    char* s = w2u((WCHAR16*)src, len < 0 ? (long)wlen((WCHAR16*)src) : len);
    size_t need = strlen(s) + (len < 0 ? 1 : 0);
    if (used) *(u32*)used = 0;
    if (!cap) { free(s); return need; }
    if (cap < need) { free(s); set_last_error(ERROR_INSUFFICIENT_BUFFER); return 0; }
    memcpy((void*)dst, s, need); free(s);
    return need;
}
W(GetUserDefaultLCID)(void) { return 0x409; }
W(GetThreadLocale)(void) { return 0x409; }
W(IsValidLocale)(u64 l, u64 f) { return 1; }
W(EnumSystemLocalesW)(u64 cb, u64 fl) { return 1; }
W(GetLocaleInfoW)(u64 lcid, u64 type, u64 buf, u64 n)
{
    n = (u32)n;
    const char* v = NULL;
    switch ((u32)type & 0x0FFFFFFF)
    {
    case 0x5C: v = "en-US"; break; case 0x59: v = "en"; break; case 0x5A: v = "US"; break;
    case 0x1004: v = "65001"; break; case 0x0B: v = "65001"; break; case 0x02: v = "English (United States)"; break;
    case 0x0E: v = "."; break; case 0x0F: v = ","; break; case 0x1001: v = "English"; break; case 0x1002: v = "United States"; break;
    case 0x07: v = "USA"; break; case 0x03: v = "ENU"; break;
    case 0x10: case 0x18: v = "3;0"; break; case 0x14: v = "$"; break; case 0x15: v = "USD"; break;
    case 0x16: v = "."; break; case 0x17: v = ","; break; case 0x50: v = ""; break; case 0x51: v = "-"; break;
    case 0x1D: v = "/"; break; case 0x1E: v = ":"; break; case 0x1F: v = "M/d/yyyy"; break; case 0x20: v = "dddd, MMMM d, yyyy"; break;
    case 0x28: v = "AM"; break; case 0x29: v = "PM"; break; case 0x1003: v = "h:mm:ss tt"; break; case 0x1009: v = "1"; break;
    case 0x19: v = "2"; break; case 0x11: v = "2"; break; case 0x12: v = "1"; break; case 0x1B: v = "0"; break; case 0x1C: v = "0"; break;
    default:
        {
            static const char* days[] = {"Monday","Tuesday","Wednesday","Thursday","Friday","Saturday","Sunday"};
            static const char* mons[] = {"January","February","March","April","May","June","July","August","September","October","November","December"};
            u32 t = (u32)type & 0xFFFF;
            static char ab[8];
            if (t >= 0x2A && t <= 0x30) v = days[t - 0x2A];
            else if (t >= 0x31 && t <= 0x37) { memcpy(ab, days[t - 0x31], 3); ab[3] = 0; v = ab; }
            else if (t >= 0x38 && t <= 0x43) v = mons[t - 0x38];
            else if (t >= 0x44 && t <= 0x4F) { memcpy(ab, mons[t - 0x44], 3); ab[3] = 0; v = ab; }
        }
    }
    if ((u32)type & 0x20000000) { if (n >= 2) *(u32*)buf = 0; return 2; }   // LOCALE_RETURN_NUMBER
    if (!v) { fprintf(stderr, "[shim] GetLocaleInfoW type 0x%x unknown\n", (u32)type); set_last_error(87); return 0; }
    u64 need; wcopy_out(v, buf, n, &need);
    if (n && n <= need) { set_last_error(ERROR_INSUFFICIENT_BUFFER); return 0; }
    return need + 1;
}
static u64 lcmap(u64 fl, WCHAR16* src, long n, WCHAR16* dst, u64 cap)
{
    if (n < 0) n = (long)wlen(src) + 1;
    if (!cap) return n;
    if (cap < (u64)n) { set_last_error(ERROR_INSUFFICIENT_BUFFER); return 0; }
    for (long i = 0; i < n; i++)
    {
        WCHAR16 c = src[i];
        if ((fl & 0x100) && c < 128) c = tolower(c);
        if ((fl & 0x200) && c < 128) c = toupper(c);
        dst[i] = c;
    }
    return n;
}
W(LCMapStringW)(u64 lcid, u64 fl, u64 src, u64 n, u64 dst, u64 cap) { return lcmap(fl, (WCHAR16*)src, (int32_t)n, (WCHAR16*)dst, (int32_t)cap); }
W(LCMapStringEx)(u64 loc, u64 fl, u64 src, u64 n, u64 dst, u64 cap, u64 a, u64 b, u64 c) { return lcmap(fl, (WCHAR16*)src, (int32_t)n, (WCHAR16*)dst, (int32_t)cap); }
W(CompareStringW)(u64 lcid, u64 fl, u64 a, u64 na, u64 b, u64 nb)
{
    long la = (int32_t)na < 0 ? (long)wlen((WCHAR16*)a) : (int32_t)na, lb = (int32_t)nb < 0 ? (long)wlen((WCHAR16*)b) : (int32_t)nb;
    WCHAR16 *pa = (WCHAR16*)a, *pb = (WCHAR16*)b;
    for (long i = 0; i < la && i < lb; i++)
    {
        WCHAR16 x = pa[i], y = pb[i];
        if (fl & 1) { if (x < 128) x = tolower(x); if (y < 128) y = tolower(y); }
        if (x != y) return x < y ? 1 : 3;
    }
    return la == lb ? 2 : la < lb ? 1 : 3;
}
W(GetStringTypeW)(u64 type, u64 src, u64 n, u64 out)
{
    long len = (int32_t)n < 0 ? (long)wlen((WCHAR16*)src) + 1 : (int32_t)n;
    WCHAR16* s = (WCHAR16*)src; uint16_t* o = (uint16_t*)out;
    for (long i = 0; i < len; i++)
    {
        WCHAR16 c = s[i]; uint16_t t = 0;
        if (c < 128)
        {
            if (isupper(c)) t |= 1 | 0x100; if (islower(c)) t |= 2 | 0x100; if (isdigit(c)) t |= 4;
            if (isspace(c)) t |= 8; if (ispunct(c)) t |= 0x10; if (iscntrl(c)) t |= 0x20;
            if (c == ' ' || c == '\t') t |= 0x40; if (isxdigit(c)) t |= 0x80;
        }
        else t = 0x100;
        o[i] = t;
    }
    return 1;
}

// ---------------- exceptions (M2 territory: log and stop for now) ----------------
W(RaiseException)(u64 code, u64 fl, u64 n, u64 args)
{
    if ((u32)code == 0x406D1388) return 0;   // MSVC SetThreadName: handled by its own __except when no debugger
    fprintf(stderr, "[shim] RaiseException 0x%08x (flags %x, %u args) - not supported until M2\n", (u32)code, (u32)fl, (u32)n);
    if ((u32)code == 0xE06D7363 && n >= 3) fprintf(stderr, "        C++ exception object %p, throw info %p\n", (void*)((u64*)args)[1], (void*)((u64*)args)[2]);
    fflush(NULL); abort();
}
W(RtlCaptureContext)(u64 ctx) { memset((void*)ctx, 0, 1232); return 0; }
W(RtlLookupFunctionEntry)(u64 pc, u64 base, u64 hist) { return 0; }
W(RtlVirtualUnwind)(u64 a, u64 b, u64 c, u64 d, u64 e, u64 f, u64 g, u64 h) { return 0; }
W(RtlUnwindEx)(u64 a, u64 b, u64 c, u64 d, u64 e, u64 f) { fprintf(stderr, "[shim] RtlUnwindEx - M2\n"); abort(); }
W(RtlUnwind)(u64 a, u64 b, u64 c, u64 d) { fprintf(stderr, "[shim] RtlUnwind - M2\n"); abort(); }
W(RtlPcToFileHeader)(u64 pc, u64 out) { u64 b = (pc >= (u64)g_img && pc < (u64)g_img + g_imgsz) ? (u64)g_img : 0; *(u64*)out = b; return b; }
W(RtlCaptureStackBackTrace)(u64 skip, u64 n, u64 out, u64 hash) { return 0; }
W(SetUnhandledExceptionFilter)(u64 f) { return 0; }
W(UnhandledExceptionFilter)(u64 p) { return 0; }

// ---------------- other DLLs ----------------
W(MessageBoxA)(u64 hwnd, u64 text, u64 cap, u64 type) { fprintf(stderr, "[shim] MessageBox: %s: %s\n", cap ? (char*)cap : "", text ? (char*)text : ""); return 1; }
W(CryptAcquireContextW)(u64 out, u64 a, u64 b, u64 c, u64 d) { *(u64*)out = 1; return 1; }
W(CryptReleaseContext)(u64 h, u64 f) { return 1; }
W(CryptGenRandom)(u64 h, u64 n, u64 buf) { getrandom((void*)buf, (u32)n, 0); return 1; }
W(CoInitializeEx)(u64 r, u64 f) { return 0; }
W(CoUninitialize)(void) { return 0; }
W(CoGetContextToken)(u64 out) { *(u64*)out = 0; return 0x80004005; }
W(CoCreateFreeThreadedMarshaler)(u64 o, u64 out) { return 0x80004001; }
W(SHGetKnownFolderPath)(u64 id, u64 fl, u64 tok, u64 out)
{
    WCHAR16* w = u2w_dup("C:\\Users\\Player\\AppData\\LocalLow");
    *(u64*)out = (u64)w; return 0;
}
W(SHGetFolderPathW)(u64 hwnd, u64 csidl, u64 tok, u64 fl, u64 buf) { u64 need; wcopy_out("C:\\Users\\Player\\Documents", buf, 260, &need); return 0; }
W(GetIfEntry)(u64 a) { return ERROR_NOT_SUPPORTED; }
W(GetAdaptersAddresses)(u64 a, u64 b, u64 c, u64 d, u64 e) { return ERROR_NOT_SUPPORTED; }
W(GetNetworkParams)(u64 a, u64 b) { return ERROR_NOT_SUPPORTED; }

W(WSAStartup)(u64 ver, u64 data) { memset((void*)data, 0, 408); *(uint16_t*)data = (uint16_t)ver; *(uint16_t*)(data + 2) = 0x0202; return 0; }
W(WSACleanup)(void) { return 0; }
W(WSAGetLastError)(void) { return cur_teb() ? cur_teb()->last_error : 0; }
W(ws_send)(u64 s, u64 buf, u64 n, u64 fl) { set_last_error(10050); return (u64)-1; }
W(SysFreeString)(u64 p) { if (p) free((void*)(p - 4)); return 0; }
W(SysStringLen)(u64 p) { return p ? *(u32*)(p - 4) / 2 : 0; }

#define E(n) {"KERNEL32.dll", #n, (void*)n, 0}
#define D(dll, n) {dll, #n, (void*)n, 0}

// ---------------- file moves and copies (Unity 2023 / .NET 8 File.Move, File.Replace, File.Copy) ----------------
static int copy_file(const char* src, const char* dst, int fail_if_exists)
{
    int in = open(src, O_RDONLY); if (in < 0) { errno_to_last(); return 0; }
    int out = open(dst, O_WRONLY | O_CREAT | O_TRUNC | (fail_if_exists ? O_EXCL : 0), 0644);
    if (out < 0) { errno_to_last(); close(in); return 0; }
    char buf[65536]; ssize_t n; int ok = 1;
    while ((n = read(in, buf, sizeof buf)) > 0) if (write(out, buf, n) != n) { ok = 0; errno_to_last(); break; }
    close(in); close(out); return ok;
}
W(MoveFileExW)(u64 a, u64 b, u64 fl)
{
    char* s = map_path((WCHAR16*)a); char* d = map_path((WCHAR16*)b); int ok;
    struct stat st;
    if (!((u32)fl & 1) && stat(d, &st) == 0) { set_last_error(ERROR_ALREADY_EXISTS); ok = 0; }
    else if (rename(s, d) == 0) ok = 1;
    else if (errno == EXDEV && ((u32)fl & 2)) { ok = copy_file(s, d, 0); if (ok) unlink(s); }
    else { errno_to_last(); ok = 0; }
    free(s); free(d); return ok;
}
W(ReplaceFileW)(u64 replaced, u64 replacement, u64 backup, u64 fl, u64 x, u64 y)
{
    char* r = map_path((WCHAR16*)replaced); char* n = map_path((WCHAR16*)replacement); char* b = backup ? map_path((WCHAR16*)backup) : NULL;
    int ok = 1;
    if (b && rename(r, b) != 0 && errno != ENOENT) { errno_to_last(); ok = 0; }
    if (ok && rename(n, r) != 0) { errno_to_last(); ok = 0; }
    free(r); free(n); free(b); return ok;
}
W(CopyFileExW)(u64 a, u64 b, u64 prog, u64 data, u64 cancel, u64 fl)
{
    char* s = map_path((WCHAR16*)a); char* d = map_path((WCHAR16*)b);
    int ok = copy_file(s, d, (u32)fl & 1); free(s); free(d); return ok;
}
W(CopyFile2)(u64 a, u64 b, u64 params)
{
    u32 fl = params ? *(u32*)(params + 4) : 0;
    char* s = map_path((WCHAR16*)a); char* d = map_path((WCHAR16*)b);
    int ok = copy_file(s, d, fl & 1); free(s); free(d);
    return ok ? 0 : 0x80070000u | (cur_teb()->last_error & 0xFFFF);
}
W(SetFileAttributesW)(u64 name, u64 attr) { char* p = map_path((WCHAR16*)name); struct stat st; int ok = stat(p, &st) == 0; if (!ok) errno_to_last(); free(p); return ok; }
W(SetFileInformationByHandle)(u64 h, u64 cls, u64 info, u64 n)
{
    int fd = hfd(h); if (fd < 0) { set_last_error(ERROR_INVALID_HANDLE); return 0; }
    if ((u32)cls == 6) return ftruncate(fd, *(int64_t*)info) == 0;   // FileEndOfFileInfo
    return 1;                                                         // basic info (times), allocation, disposition: accepted
}

bx_import_t shim_misc_table[] = {
    E(VirtualAlloc), E(VirtualFree), E(VirtualQuery),
    E(GetProcessHeap), E(HeapAlloc), E(HeapFree), E(HeapReAlloc), E(HeapSize), E(HeapQueryInformation), E(GlobalAlloc), E(GlobalFree),
    E(GetStdHandle), E(SetStdHandle), E(CreateFileW), E(ReadFile), E(WriteFile), E(SetFilePointerEx), E(SetFilePointer), E(GetFileSizeEx),
    E(GetFileType), E(FlushFileBuffers), E(SetEndOfFile), E(GetFileAttributesExW), E(GetFileInformationByHandleEx), E(GetFullPathNameW),
    E(DeleteFileW), E(CreateDirectoryW), E(RemoveDirectoryW), E(GetCurrentDirectoryW), E(FindFirstFileExW), E(FindNextFileW), E(FindClose),
    E(CreateFileMappingW), E(OpenFileMappingW), E(MapViewOfFile), E(UnmapViewOfFile), E(GetOverlappedResult),
    E(GetConsoleMode), E(GetConsoleOutputCP), E(WriteConsoleW), E(ReadConsoleW),
    E(QueryPerformanceCounter), E(QueryPerformanceFrequency), E(GetSystemTimeAsFileTime), E(GetSystemTimes),
    E(GetTimeZoneInformation), E(GetDynamicTimeZoneInformation),
    E(GetSystemInfo), E(GetNativeSystemInfo), E(GetVersionExW), E(IsProcessorFeaturePresent), E(IsDebuggerPresent), E(GetStartupInfoW),
    E(ExitProcess), E(TerminateProcess), E(EncodePointer), E(DecodePointer), E(InitializeSListHead), E(InterlockedFlushSList), E(FormatMessageW),
    E(GetCommandLineW), E(GetCommandLineA), E(GetEnvironmentStringsW), E(FreeEnvironmentStringsW), E(GetEnvironmentVariableW), E(SetEnvironmentVariableW),
    E(GetModuleHandleW), E(GetModuleHandleExW), E(GetModuleFileNameW), E(GetProcAddress), E(LoadLibraryW), E(LoadLibraryExW), E(FreeLibrary),
    E(GetACP), E(GetOEMCP), E(IsValidCodePage), E(GetCPInfo), E(MultiByteToWideChar), E(WideCharToMultiByte),
    E(GetUserDefaultLCID), E(GetThreadLocale), E(IsValidLocale), E(EnumSystemLocalesW), E(GetLocaleInfoW), E(LCMapStringW), E(LCMapStringEx),
    E(CompareStringW), E(GetStringTypeW),
    E(MoveFileExW), E(ReplaceFileW), E(CopyFileExW), E(CopyFile2), E(SetFileAttributesW), E(SetFileInformationByHandle),
    E(RtlPcToFileHeader), E(SetUnhandledExceptionFilter), E(UnhandledExceptionFilter),
    D("USER32.dll", MessageBoxA), D("ADVAPI32.dll", CryptAcquireContextW), D("ADVAPI32.dll", CryptReleaseContext), D("ADVAPI32.dll", CryptGenRandom),
    D("ole32.dll", CoInitializeEx), D("ole32.dll", CoUninitialize), D("ole32.dll", CoTaskMemAlloc), D("ole32.dll", CoTaskMemFree),
    D("ole32.dll", CoGetContextToken), D("ole32.dll", CoCreateFreeThreadedMarshaler),
    D("SHELL32.dll", SHGetKnownFolderPath), D("SHELL32.dll", SHGetFolderPathW),
    {"WS2_32.dll", "#115", (void*)WSAStartup, 0}, {"WS2_32.dll", "#116", (void*)WSACleanup, 0},
    {"WS2_32.dll", "#111", (void*)WSAGetLastError, 0}, {"WS2_32.dll", "#19", (void*)ws_send, 0},
    {"OLEAUT32.dll", "#6", (void*)SysFreeString, 0}, {"OLEAUT32.dll", "#7", (void*)SysStringLen, 0},
    D("IPHLPAPI.DLL", GetIfEntry), D("IPHLPAPI.DLL", GetAdaptersAddresses), D("IPHLPAPI.DLL", GetNetworkParams),
    {NULL, NULL, NULL, 0}
};

// ---------------- lookup ----------------
#define MAXDYN 512
static bx_import_t dyn[MAXDYN]; static int ndyn;
bx_import_t* shim_lookup(const char* dll, const char* name)
{
    bx_import_t* tabs[] = {shim_seh_table, shim_core_table, shim_misc_table, shim_extra_table};
    for (int t = 0; t < 4; t++)
        for (bx_import_t* e = tabs[t]; e->name; e++)
            if (!strcmp(e->name, name) && !strcasecmp(e->dll, dll)) return e;
    for (int i = 0; i < ndyn; i++) if (!strcmp(dyn[i].name, name) && !strcasecmp(dyn[i].dll, dll)) return &dyn[i];
    bx_import_t* e = &dyn[ndyn++];
    e->dll = strdup(dll); e->name = strdup(name); e->fn = NULL;
    return e;
}
// GetProcAddress: any implemented function by name, regardless of DLL
static void* dyn_proc(const char* name)
{
    static struct { const char* name; void* br; } cache[256]; static int nc;
    for (int i = 0; i < nc; i++) if (!strcmp(cache[i].name, name)) return cache[i].br;
    bx_import_t* tabs[] = {shim_seh_table, shim_core_table, shim_misc_table, shim_extra_table};
    for (int t = 0; t < 4; t++)
        for (bx_import_t* e = tabs[t]; e->name; e++)
            if (!strcmp(e->name, name))
            {
                void* br = bx_import_bridge(e);
                if (nc < 256) { cache[nc].name = e->name; cache[nc].br = br; nc++; }
                return br;
            }
    return NULL;
}
