#include "shim.h"
#include "movie_path.h"
#include <time.h>
#include <errno.h>
#include <unistd.h>

static u64 frequency(void) { return 10000000; }
static u64 counter(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * frequency() + ts.tv_nsec / 100;
}

// Windows tm ends after the first nine integers. Bionic also stores timezone
// information, so never pass a guest tm directly to libc.
typedef struct { int fields[9]; } win_tm;
_Static_assert(offsetof(struct tm, tm_isdst) == 8 * sizeof(int), "tm layout");
static int to_tm(win_tm *out, const time_t *t, int local)
{
    struct tm value;
    if (!out || !t || !(local ? localtime_r(t, &value) : gmtime_r(t, &value))) return EINVAL;
    memcpy(out, &value, sizeof *out);
    return 0;
}
static int utc(win_tm *out, const time_t *t) { return to_tm(out, t, 0); }
static int local_tm(win_tm *out, const time_t *t) { return to_tm(out, t, 1); }
static time_t from_utc(win_tm *in)
{
    struct tm value = {0};
    memcpy(&value, in, sizeof *in);
    time_t t = timegm(&value);
    memcpy(in, &value, sizeof *in);
    return t;
}

// MSVC's in-place mutex reserves 80 bytes on x64. Keep native state in
// that storage and maintain the owning thread for _Mtx_current_owns.
typedef struct { pthread_mutex_t lock; int owner; unsigned depth; } mutex_t;
_Static_assert(sizeof(mutex_t) <= 80, "mutex storage");
static int init_mutex(mutex_t *m, int flags)
{
    (void)flags;
    pthread_mutexattr_t attr;
    pthread_mutexattr_init(&attr);
    pthread_mutexattr_settype(&attr, PTHREAD_MUTEX_RECURSIVE);
    int error = pthread_mutex_init(&m->lock, &attr);
    pthread_mutexattr_destroy(&attr);
    m->owner = 0;
    m->depth = 0;
    return error;
}
static int lock_mutex(mutex_t *m)
{
    if (pthread_mutex_lock(&m->lock)) return 4;
    __atomic_store_n(&m->owner, gettid(), __ATOMIC_RELAXED);
    ++m->depth;
    return 0;
}
static int owns(mutex_t *m) { return __atomic_load_n(&m->owner, __ATOMIC_RELAXED) == gettid(); }
static int unlock_mutex(mutex_t *m)
{
    if (!owns(m)) return 4;
    if (!--m->depth) __atomic_store_n(&m->owner, 0, __ATOMIC_RELAXED);
    return pthread_mutex_unlock(&m->lock) ? 4 : 0;
}

// The engine has static TLS. Windows refuses to disable thread callbacks
// for modules with active static TLS.
static int disable_thread_calls(void) { set_last_error(87); return 0; }

#define CPP(name, fn) {"MSVCP140.dll", name, (void *)(fn), 0}
#define TIME(name, fn) {"api-ms-win-crt-time-l1-1-0.dll", name, (void *)(fn), 0}
// MSVC condition waits temporarily release the associated mutex. The
// timeout is an absolute UTC timestamp in seconds and nanoseconds.
static int wait_until(pthread_cond_t *cond, mutex_t *m, const struct timespec *timeout)
{
    if (!owns(m) || m->depth != 1) return 4;
    struct timespec deadline;
    if (timeout) {
        deadline.tv_sec = timeout->tv_sec;
        deadline.tv_nsec = (int32_t)timeout->tv_nsec;
    }
    m->depth = 0;
    __atomic_store_n(&m->owner, 0, __ATOMIC_RELAXED);
    int r = timeout ? pthread_cond_timedwait(cond, &m->lock, &deadline)
                    : pthread_cond_wait(cond, &m->lock);
    __atomic_store_n(&m->owner, gettid(), __ATOMIC_RELAXED);
    m->depth = 1;
    return r == ETIMEDOUT ? 2 : r ? 4 : 0;
}
static int wait_cond(pthread_cond_t *cond, mutex_t *m) { return wait_until(cond, m, NULL); }
static int init_cond(pthread_cond_t *cond) { return pthread_cond_init(cond, NULL); }

static int execute_once(u64 *flag, void *callback, u64 arg)
{
    static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
    static pthread_cond_t changed = PTHREAD_COND_INITIALIZER;
    pthread_mutex_lock(&lock);
    while (*flag == 1) pthread_cond_wait(&changed, &lock);
    if (*flag) { pthread_mutex_unlock(&lock); return 1; }
    *flag = 1;
    pthread_mutex_unlock(&lock);
    void *ctx = NULL;
    int ok = bx_call(callback, 3, (u64)flag, arg, (u64)&ctx);
    pthread_mutex_lock(&lock);
    *flag = ok ? 2 : 0;
    pthread_cond_broadcast(&changed);
    pthread_mutex_unlock(&lock);
    return ok;
}

// An empty MSVC exception_ptr is a pair of null pointers.
static void empty_exception(u64 *p) { p[0] = p[1] = 0; }
static int has_exception(const u64 *p) { return p[0] != 0; }

// The MSVC task object owns its callback and data. Copy both before the
// callback can run since completing the task may destroy the object.
typedef struct { void *work, *fn; u64 arg; } chore_t;
static void *run_chore(void *arg)
{
    chore_t c = *(chore_t *)arg;
    free(arg);
    bx_call(c.fn, 1, c.arg);
    return NULL;
}
static int schedule(chore_t *c)
{
    chore_t *copy = malloc(sizeof *copy);
    if (!copy) return ENOMEM;
    *copy = *c;
    c->work = c;
    pthread_t thread;
    int r = shim_spawn(run_chore, copy, &thread);
    if (r) { c->work = NULL; free(copy); return r; }
    pthread_detach(thread);
    return 0;
}
static void release_chore(chore_t *c) { c->work = NULL; }

bx_import_t hades_platform[] = {
    CPP("?_Schedule_chore@details@Concurrency@@YAHPEAU_Threadpool_chore@12@@Z", schedule),
    CPP("?_Release_chore@details@Concurrency@@YAXPEAU_Threadpool_chore@12@@Z", release_chore),
    CPP("?GetCurrentThreadId@platform@details@Concurrency@@YAJXZ", gettid),
    CPP("?__ExceptionPtrCreate@@YAXPEAX@Z", empty_exception),
    CPP("?__ExceptionPtrToBool@@YA_NPEBX@Z", has_exception),
    CPP("?_Execute_once@std@@YAHAEAUonce_flag@1@P6AHPEAX1PEAPEAX@Z1@Z", execute_once),
    CPP("_Cnd_init_in_situ", init_cond), CPP("_Cnd_destroy_in_situ", pthread_cond_destroy),
    CPP("_Cnd_wait", wait_cond), CPP("_Cnd_timedwait", wait_until),
    CPP("_Cnd_broadcast", pthread_cond_broadcast),
    CPP("_Query_perf_frequency", frequency), CPP("_Query_perf_counter", counter),
    CPP("_Mtx_init_in_situ", init_mutex), CPP("_Mtx_destroy_in_situ", pthread_mutex_destroy),
    CPP("_Mtx_lock", lock_mutex), CPP("_Mtx_unlock", unlock_mutex), CPP("_Mtx_current_owns", owns),
    TIME("_gmtime64_s", utc), TIME("_localtime64_s", local_tm),
    TIME("_time64", time), TIME("_mkgmtime64", from_utc),
    {"KERNEL32.dll", "DisableThreadLibraryCalls", (void *)disable_thread_calls, 0},
    {0}
};

static void *cached_create_mutex, *cached_getattrs, *cached_find_first;
static pthread_once_t platform_imports_once = PTHREAD_ONCE_INIT;
static void init_platform_imports(void)
{
    for (bx_import_t *p = shim_core_table; p->name; ++p)
        if (!strcmp(p->name, "CreateMutexW")) cached_create_mutex = p->fn;
    for (bx_import_t *p = shim_misc_table; p->name; ++p) {
        if (!strcmp(p->name, "GetFileAttributesExW")) cached_getattrs = p->fn;
        else if (!strcmp(p->name, "FindFirstFileExW")) cached_find_first = p->fn;
    }
}
static u64 create_mutex(u64 sa, u64 own, const char *name)
{
    (void)name;
    pthread_once(&platform_imports_once, init_platform_imports);
    if (!cached_create_mutex) return 0;
    set_last_error(0);
    return ((u64 (*)(u64, u64, u64))cached_create_mutex)(sa, own, 0);
}
static u32 attributes(WCHAR16 *name)
{
    pthread_once(&platform_imports_once, init_platform_imports);
    if (!cached_getattrs) return UINT32_MAX;
    u32 data[10];
    u64 ok = ((u64 (*)(u64, u64, u64))cached_getattrs)((u64)name, 0, (u64)data);
    return ok ? data[0] : UINT32_MAX;
}
static void debug_string(const char *text)
{
    if (text && *text) fprintf(stderr, "[engine] %.1024s\n", text);
}
static u64 find_first(u64 name, u64 data)
{
    typedef u64 (*find_ex_t)(u64, u64, u64, u64, u64, u64);
    pthread_once(&platform_imports_once, init_platform_imports);
    if (cached_find_first) {
            u64 h = ((find_ex_t)cached_find_first)(name, 0, data, 0, 0, 0);
            // Fall back to Content/Movies/720p only when the original lookup
            // fails, preserving other installs and mods.
            if (h == INVALID_HANDLE) {
                char *path = w2u((WCHAR16 *)name, -1);
                char alt[PATH_MAX];
                if (path && movie_720p_fallback(path, alt, sizeof alt)) {
                    WCHAR16 *wide = u2w_dup(alt);
                    h = ((find_ex_t)cached_find_first)((u64)wide, 0, data, 0, 0, 0);
                    free(wide);
                }
                free(path);
            }
            return h;
        }
    return INVALID_HANDLE;
}
// Returns the length, or the size needed when the buffer is too small. The
// engine asks for that size first and fails on a length of zero.
static u32 system_folder(WCHAR16 *out, u32 room)
{
    static const char path[] = "C:\\Windows\\System32";
    if (!out || room < sizeof path) return sizeof path;
    for (size_t i = 0; i < sizeof path; ++i) out[i] = path[i];
    return sizeof path - 1;
}
static u32 ticks(void) { return counter() / 10000; }
bx_import_t hades_kernel[] = {
    {"KERNEL32.dll", "FindFirstFileW", (void *)find_first, 0},
    {"KERNEL32.dll", "GetSystemDirectoryW", (void *)system_folder, 0},
    {"KERNEL32.dll", "GetTickCount", (void *)ticks, 0},
    {"WINMM.dll", "timeGetTime", (void *)ticks, 0},
    {"KERNEL32.dll", "CreateMutexA", (void *)create_mutex, 0},
    {"KERNEL32.dll", "GetFileAttributesW", (void *)attributes, 0},
    {"KERNEL32.dll", "OutputDebugStringA", (void *)debug_string, 0},
    {0}
};
