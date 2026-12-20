// Win32 shim, core: TEB, static TLS, threads, handles, waits, locks.
#define _GNU_SOURCE
#include <pthread.h>
#include <unistd.h>
#include <errno.h>
#include <time.h>
#include <limits.h>
#include <stdatomic.h>
#include <sys/syscall.h>
#include <linux/futex.h>
#include <sys/mman.h>
#include <signal.h>
#include "shim.h"

static pthread_key_t teb_key;
static pthread_once_t teb_once = PTHREAD_ONCE_INIT;
static uint8_t* img_base; static size_t img_size; static uint32_t img_tls_rva;
static uint8_t fake_peb[0x1000];

// Static TLS of every PE image loaded in this process (main exe + DXVK DLLs).
// Windows assigns one TLS array slot per image; each thread gets its own copy
// of that image's TLS template. Keep Driving adds two DXVK DLLs at runtime.
#define MAX_TLS_IMAGES 12
static struct { uint8_t* base; uint32_t rva; } tls_images[MAX_TLS_IMAGES];
static int ntls_images;

static void thread_gone(void* p);
static void mk_key(void) { pthread_key_create(&teb_key, thread_gone); }
teb_t* cur_teb(void) { pthread_once(&teb_once, mk_key); return pthread_getspecific(teb_key); }
void set_last_error(u32 e) { teb_t* t = cur_teb(); if (t) t->last_error = e; }

static int register_tls_image(uint8_t* base, uint32_t rva)
{
    if (!rva || ntls_images >= MAX_TLS_IMAGES) return -1;
    int slot = ntls_images++;
    tls_images[slot].base = base; tls_images[slot].rva = rva;
    uint8_t* d = base + rva;
    // AddressOfIndex points to the image's DWORD slot where Windows stores the
    // TLS index the code later reads.
    u64 idxp = *(u64*)(d + 16);
    if (idxp) *(volatile u32 *)idxp = (u32)slot;
    return slot;
}

void shim_set_image(uint8_t* base, size_t size, uint32_t tls_rva)
{
    img_base = base; img_size = size; img_tls_rva = tls_rva;
    ntls_images = 0;
    if (tls_rva) register_tls_image(base, tls_rva);
}
void shim_add_image(uint8_t* base, size_t size, uint32_t tls_rva)
{
    (void)size;
    if (!tls_rva) return;
    int slot = register_tls_image(base, tls_rva);
    if (slot < 0) return;
    teb_t* t = cur_teb();
    if (!t) return;
    u64* arr = (u64*)t->tls_pointer;
    if (!arr) { arr = calloc(64, 8); t->tls_pointer = (u64)arr; }
    uint8_t* d = base + tls_rva;
    u64 start = *(u64*)d, end = *(u64*)(d + 8);
    u32 zero = *(u32*)(d + 32);
    size_t n = end > start ? end - start : 0;
    uint8_t* blk = calloc(1, n + zero + 64);
    if (n) memcpy(blk, (void*)start, n);
    arr[slot] = (u64)blk;
}

static long futex(void* addr, int op, int val, const struct timespec* ts) { return syscall(SYS_futex, addr, op, val, ts, NULL, 0); }
static u64 gettid_(void) { return (u64)syscall(SYS_gettid); }

// ---------------- handles ----------------
#define MAXH 4096
static hobj_t htab[MAXH];
static pthread_mutex_t hlock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t hcond = PTHREAD_COND_INITIALIZER;   // broadcast on any signal-state change

u64 h_new(int type)
{
    pthread_mutex_lock(&hlock);
    for (int i = 1; i < MAXH; i++)
        if (htab[i].type == H_FREE)
        {
            memset(&htab[i], 0, sizeof htab[i]);
            htab[i].type = type; htab[i].refs = 1; htab[i].fd = -1;
            pthread_mutex_unlock(&hlock);
            return (u64)i * 4;
        }
    pthread_mutex_unlock(&hlock);
    fprintf(stderr, "[shim] out of handles\n");
    return 0;
}
hobj_t* h_get(u64 h)
{
    if (h == (u64)-2) { teb_t* t = cur_teb(); return t && t->thr ? h_get(t->thr->handle) : NULL; }
    if (h % 4 || h / 4 >= MAXH || h == 0) return NULL;
    hobj_t* o = &htab[h / 4];
    return o->type == H_FREE ? NULL : o;
}
void h_close(u64 h)
{
    hobj_t* o = h_get(h);
    if (!o) return;
    pthread_mutex_lock(&hlock);
    if (--o->refs <= 0)
    {
        if (o->type == H_FILE && o->fd > 2) close(o->fd);
        if (o->type == H_MAPPING && o->fd >= 0) close(o->fd);
        o->type = H_FREE;
    }
    pthread_mutex_unlock(&hlock);
}

// ---------------- TEB / static TLS ----------------
static void setup_static_tls(teb_t* t)
{
    if (!ntls_images) return;
    u64* arr = calloc(64, 8);
    for (int i = 0; i < ntls_images; ++i) {
        uint8_t* d = tls_images[i].base + tls_images[i].rva;
        u64 start = *(u64*)d, end = *(u64*)(d + 8);
        u32 zero = *(u32*)(d + 32);
        size_t n = end > start ? end - start : 0;
        uint8_t* blk = calloc(1, n + zero + 64);
        if (n) memcpy(blk, (void*)start, n);
        arr[i] = (u64)blk;
    }
    t->tls_pointer = (u64)arr;
}

static void call_one_image_tls(int i, u32 reason)
{
    uint8_t* d = tls_images[i].base + tls_images[i].rva;
    u64 cbs = *(u64*)(d + 24);
    for (u64* p = (u64*)cbs; p && *p; p++)
        bx_call((void*)*p, 3, (u64)tls_images[i].base, (u64)reason, (u64)0);
}
static void call_tls_callbacks(u32 reason)
{
    for (int i = 0; i < ntls_images; ++i) call_one_image_tls(i, reason);
}
void shim_call_tls_callbacks(u32 reason) { call_tls_callbacks(reason); }
void shim_call_image_callbacks(uint8_t* base, u32 reason)
{
    for (int i = 0; i < ntls_images; ++i)
        if (tls_images[i].base == base) call_one_image_tls(i, reason);
}

static thread_obj_t* new_thread_obj(void)
{
    thread_obj_t* th = calloc(1, sizeof *th);
    th->handle = h_new(H_THREAD);
    h_get(th->handle)->thr = th;
    return th;
}

static teb_t* make_teb(thread_obj_t* th, void* lo, void* hi)
{
    teb_t* t = mmap(NULL, sizeof(teb_t) + 4096, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    t->self = (u64)t; t->pid = getpid(); t->tid = gettid_(); t->peb = (u64)fake_peb;
    t->stack_base = (u64)hi; t->stack_limit = (u64)lo;
    t->thr = th; t->emu = bx_current_emu();
    th->teb = t; th->tid = t->tid; th->emu = t->emu;
    setup_static_tls(t);
    pthread_once(&teb_once, mk_key);
    pthread_setspecific(teb_key, t);
    bx_set_gs(t);
    return t;
}

// Stacks of attached native threads, kept when the thread ends and given to the next one.
#define ATTACH_STACK (2u << 20)
static void* spare_stack[64];
static int n_spare;

// A native thread is ending. The game's GC keeps its record of the thread (nothing detaches it) and goes on
// scanning from the stack pointer it gets for it, so the thread is marked done, which makes GetThreadContext
// answer with an empty stack, and its stack stays mapped. Runs on the third round of destructors: by then
// Box64's own has freed the emulator, so nothing uses the stack any more.
static void thread_gone(void* p)
{
    teb_t* t = p; thread_obj_t* th = t->thr;
    if (th->gone++ < 2) { pthread_setspecific(teb_key, t); return; }
    pthread_mutex_lock(&hlock);
    th->emu = NULL;
    static int logged;
    if (logged < 40) { logged++; fprintf(stderr, "[shim] native thread %d ended\n", (int)t->tid); }
    __atomic_store_n(&th->done, 1, __ATOMIC_RELEASE);
    pthread_cond_broadcast(&hcond);
    if (th->attach_stack && n_spare < 64)
    {
        madvise(th->attach_stack, ATTACH_STACK, MADV_DONTNEED);
        spare_stack[n_spare++] = th->attach_stack;
    }
    pthread_mutex_unlock(&hlock);
}

static void install_suspend_handler(void);
void shim_thread_attach(int is_main)
{
    if (cur_teb()) return;
    install_suspend_handler();
    void *lo = NULL, *hi = NULL, *spare = NULL;
    thread_obj_t* th = new_thread_obj();
    if (is_main) { bx_main_stack(&lo, &hi); shim_note_stack(lo, hi); }
    else
    {
        pthread_mutex_lock(&hlock);
        if (n_spare) spare = spare_stack[--n_spare];
        pthread_mutex_unlock(&hlock);
        lo = spare;
        bx_thread_setup(ATTACH_STACK, &lo, &hi);
        if (lo && lo != spare) shim_note_stack(lo, hi);
        th->attach_stack = lo;
    }
    make_teb(th, lo, hi);
}

// ---------------- threads ----------------
// Stack sharing: one block per thread, x86 stack in the lower part, native pthread stack above it.
// TEB StackBase = top of the block, so the GC's scan from the x86 RSP up also covers native frames.
#define X86_STACK (2u << 20)
#define NAT_STACK (1u << 20)
static int shared_stack(thread_obj_t* th, pthread_attr_t* at)
{
    size_t total = X86_STACK + NAT_STACK;
    uint8_t* b = mmap(NULL, total, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
    if (b == MAP_FAILED) return -1;
    th->stack_lo = b; th->x86_size = X86_STACK; th->total_size = total;
    return pthread_attr_setstack(at, b + X86_STACK, NAT_STACK);
}
static void attach_shared(thread_obj_t* th)
{
    bx_thread_setup_on(th->stack_lo, th->x86_size);
    shim_note_stack(th->stack_lo, th->stack_lo + th->total_size);
    make_teb(th, th->stack_lo, th->stack_lo + th->total_size);
}

static void* thread_tramp(void* arg)
{
    thread_obj_t* th = arg;
    attach_shared(th);
    fprintf(stderr, "[shim] guest thread tid=%llx start=%llx\n",
            (unsigned long long)gettid_(), (unsigned long long)th->start);
    pthread_mutex_lock(&hlock);
    while (th->suspended) pthread_cond_wait(&hcond, &hlock);
    pthread_mutex_unlock(&hlock);
    call_tls_callbacks(2 /*DLL_THREAD_ATTACH*/);
    u32 rc = (u32)bx_call((void*)th->start, 1, th->param);
    call_tls_callbacks(3 /*DLL_THREAD_DETACH*/);
    pthread_mutex_lock(&hlock);
    th->exit_code = rc; th->done = 1;
    pthread_cond_broadcast(&hcond);
    pthread_mutex_unlock(&hlock);
    return NULL;
}

W(CreateThread)(u64 sa, u64 stack, u64 start, u64 param, u64 flags, u64 tidp)
{
    thread_obj_t* th = new_thread_obj();
    th->start = start; th->param = param; th->suspended = (flags & 4) ? 1 : 0;
    h_get(th->handle)->refs++;        // one ref for the running thread
    pthread_t pt; pthread_attr_t at; pthread_attr_init(&at);
    pthread_attr_setdetachstate(&at, PTHREAD_CREATE_DETACHED);
    shared_stack(th, &at);
    pthread_create(&pt, &at, thread_tramp, th);
    while (!th->tid) sched_yield();
    if (tidp) *(u32*)tidp = (u32)th->tid;
    return th->handle;
}

// native test/host threads that run x86 code, with the same shared-stack layout
struct spawn_arg { thread_obj_t* th; void* (*fn)(void*); void* arg; };
static void* spawn_tramp(void* p)
{
    struct spawn_arg sa = *(struct spawn_arg*)p; free(p);
    attach_shared(sa.th);
    void* r = sa.fn(sa.arg);
    sa.th->done = 1;
    return r;
}
int shim_spawn(void* (*fn)(void*), void* arg, pthread_t* out)
{
    install_suspend_handler();
    struct spawn_arg* sa = malloc(sizeof *sa);
    sa->th = new_thread_obj(); sa->fn = fn; sa->arg = arg;
    pthread_attr_t at; pthread_attr_init(&at);
    if (shared_stack(sa->th, &at)) return -1;
    return pthread_create(out, &at, spawn_tramp, sa);
}

// ---------------- suspension for the GC ----------------
// SuspendThread signals the target; its handler stops at a safe point (see bx_suspend_regs),
// publishes its x86 registers, acks with the request generation and sleeps until resumed.
#define SIG_SUSPEND (SIGRTMIN + 6)
int susp_kind[4], susp_calls;
static void suspend_handler(int sig, siginfo_t* si, void* uc)
{
    int saved_errno = errno;
    teb_t* t = cur_teb();
    thread_obj_t* th = t ? t->thr : NULL;
    if (!th || __atomic_load_n(&th->scount, __ATOMIC_ACQUIRE) <= 0) { errno = saved_errno; return; }
    u64 rsp;
    int kind = bx_suspend_regs(uc, th->sregs, &th->srip, &rsp, (u64)__builtin_frame_address(0) - 512);
    __atomic_add_fetch(&susp_kind[kind], 1, __ATOMIC_RELAXED);
    if (!kind)
    {
        errno = saved_errno;            // not a safe point: SuspendThread signals again shortly
        return;
    }
    th->sregs[4] = rsp;
    int32_t v;
    while ((v = __atomic_load_n(&th->scount, __ATOMIC_ACQUIRE)) > 0)
    {
        int32_t g = __atomic_load_n(&th->sgen, __ATOMIC_ACQUIRE);
        if (__atomic_load_n(&th->sack, __ATOMIC_ACQUIRE) != g)
        {
            __atomic_store_n(&th->sack, g, __ATOMIC_RELEASE);
            futex((void*)&th->sack, FUTEX_WAKE_PRIVATE, INT_MAX, NULL);
        }
        futex((void*)&th->scount, FUTEX_WAIT_PRIVATE, v, NULL);
    }
    errno = saved_errno;
}
static void install_suspend_handler(void)
{
    static int done;
    if (__atomic_exchange_n(&done, 1, __ATOMIC_ACQ_REL)) return;
    struct sigaction sa; memset(&sa, 0, sizeof sa);
    sa.sa_sigaction = suspend_handler; sa.sa_flags = SA_SIGINFO | SA_RESTART;
    sigemptyset(&sa.sa_mask);
    sigaction(SIG_SUSPEND, &sa, NULL);
}
static int susp_stats_retries;
W(SuspendThread)(u64 h)
{
    hobj_t* o = h_get(h); if (!o || !o->thr) { set_last_error(ERROR_INVALID_HANDLE); return (u64)-1; }
    thread_obj_t* th = o->thr;
    if (th->tid == gettid_()) { set_last_error(5); return (u64)-1; }
    __atomic_add_fetch(&susp_calls, 1, __ATOMIC_RELAXED);
    int32_t prev = __atomic_fetch_add(&th->scount, 1, __ATOMIC_ACQ_REL);
    if (prev == 0 && !th->done)
    {
        int32_t g = __atomic_add_fetch(&th->sgen, 1, __ATOMIC_ACQ_REL);
        for (int tries = 0; __atomic_load_n(&th->sack, __ATOMIC_ACQUIRE) != g && !th->done; tries++)
        {
            if (syscall(SYS_tgkill, getpid(), (pid_t)th->tid, SIG_SUSPEND) < 0) break;
            if (tries) susp_stats_retries++;
            struct timespec ts = {0, tries < 10 ? 50000 : 1000000};
            int32_t a = __atomic_load_n(&th->sack, __ATOMIC_ACQUIRE);
            if (a != g) futex((void*)&th->sack, FUTEX_WAIT_PRIVATE, a, &ts);
        }
    }
    return prev;
}
W(ResumeThread)(u64 h)
{
    hobj_t* o = h_get(h); if (!o || !o->thr) return (u64)-1;
    thread_obj_t* th = o->thr;
    if (th->suspended)      // CREATE_SUSPENDED start gate
    {
        pthread_mutex_lock(&hlock);
        int prev = th->suspended;
        if (prev) th->suspended--;
        pthread_cond_broadcast(&hcond);
        pthread_mutex_unlock(&hlock);
        return prev;
    }
    int32_t prev = __atomic_load_n(&th->scount, __ATOMIC_ACQUIRE);
    if (prev > 0 && __atomic_sub_fetch(&th->scount, 1, __ATOMIC_ACQ_REL) == 0)
        futex((void*)&th->scount, FUTEX_WAKE_PRIVATE, INT_MAX, NULL);
    return prev;
}
W(GetThreadContext)(u64 h, u64 ctx)
{
    hobj_t* o = h_get(h); if (!o || !o->thr) return 0;
    thread_obj_t* th = o->thr;
    u64 r[16] = {0}, rip = 0;
    // a thread that has ended: no registers, and a stack pointer at the very top of its (still mapped) stack
    if (__atomic_load_n(&th->done, __ATOMIC_ACQUIRE)) { if (!th->teb || !th->teb->stack_base) return 0; r[4] = th->teb->stack_base - 16; }
    else if (!th->emu) return 0;
    else if (__atomic_load_n(&th->scount, __ATOMIC_ACQUIRE) > 0 && __atomic_load_n(&th->sack, __ATOMIC_ACQUIRE) == th->sgen)
    { memcpy(r, th->sregs, sizeof r); rip = th->srip; }
    else bx_get_regs(th->emu, r, &rip);
    // CONTEXT: Rax at 0x78 .. R15 at 0xF0 in x86 register order, Rip at 0xF8
    memcpy((void*)(ctx + 0x78), r, 16 * 8);
    *(u64*)(ctx + 0xF8) = rip;
    return 1;
}
int shim_suspend_retries(void) { return susp_stats_retries; }
W(GetExitCodeThread)(u64 h, u64 out)
{
    hobj_t* o = h_get(h); if (!o || !o->thr) return 0;
    *(u32*)out = o->thr->done ? o->thr->exit_code : 259 /*STILL_ACTIVE*/;
    return 1;
}
W(GetCurrentThread)(void) { return (u64)-2; }
W(GetCurrentProcess)(void) { return (u64)-1; }
W(GetCurrentThreadId)(void) { return cur_teb() ? cur_teb()->tid : gettid_(); }
W(GetCurrentProcessId)(void) { return getpid(); }
W(SetThreadPriority)(u64 h, u64 p) { return 1; }
W(GetThreadPriority)(u64 h) { return 0; }
W(SwitchToThread)(void) { sched_yield(); return 1; }
W(DuplicateHandle)(u64 sp, u64 src, u64 tp, u64 out, u64 access, u64 inherit, u64 opts)
{
    if (src == (u64)-2) { teb_t* t = cur_teb(); src = t->thr->handle; }
    if (src == (u64)-1) { if (out) *(u64*)out = (u64)-1; return 1; }
    hobj_t* o = h_get(src); if (!o) { set_last_error(ERROR_INVALID_HANDLE); return 0; }
    pthread_mutex_lock(&hlock); o->refs++; pthread_mutex_unlock(&hlock);
    if (out) *(u64*)out = src;
    if (opts & 1 /*DUPLICATE_CLOSE_SOURCE*/) h_close(src);
    return 1;
}
W(CloseHandle)(u64 h) { if (h == (u64)-1 || h == (u64)-2) return 1; if (!h_get(h)) { set_last_error(ERROR_INVALID_HANDLE); return 0; } h_close(h); return 1; }

// ---------------- TLS slots ----------------
static uint64_t tls_used;
W(TlsAlloc)(void)
{
    for (int i = 0; i < 64; i++) if (!(atomic_fetch_or((_Atomic uint64_t*)&tls_used, 1ull << i) & (1ull << i))) return i;
    return 0xFFFFFFFF;
}
W(TlsFree)(u64 i) { i = (u32)i; atomic_fetch_and((_Atomic uint64_t*)&tls_used, ~(1ull << (i & 63))); return 1; }
W(TlsGetValue)(u64 i) { i = (u32)i; teb_t* t = cur_teb(); t->last_error = 0; return i < 64 ? t->tls_slots[i] : 0; }
W(TlsSetValue)(u64 i, u64 v) { i = (u32)i; if (i >= 64) return 0; cur_teb()->tls_slots[i] = v; return 1; }

W(GetLastError)(void) { teb_t* t = cur_teb(); return t ? t->last_error : 0; }
W(SetLastError)(u64 e) { set_last_error((u32)e); return 0; }

// ---------------- events / mutexes / semaphores / waits ----------------
W(CreateEventW)(u64 sa, u64 manual, u64 initial, u64 name)
{
    u64 h = h_new(H_EVENT); hobj_t* o = h_get(h); o->manual = !!(u32)manual; o->signaled = !!(u32)initial; return h;
}
W(SetEvent)(u64 h) { hobj_t* o = h_get(h); if (!o) return 0; pthread_mutex_lock(&hlock); o->signaled = 1; pthread_cond_broadcast(&hcond); pthread_mutex_unlock(&hlock); return 1; }
W(ResetEvent)(u64 h) { hobj_t* o = h_get(h); if (!o) return 0; pthread_mutex_lock(&hlock); o->signaled = 0; pthread_mutex_unlock(&hlock); return 1; }
W(CreateMutexW)(u64 sa, u64 own, u64 name)
{
    u64 h = h_new(H_MUTEX); hobj_t* o = h_get(h);
    if ((u32)own) { o->owner = GetCurrentThreadId(); o->count = 1; }
    return h;
}
W(ReleaseMutex)(u64 h)
{
    hobj_t* o = h_get(h); if (!o) return 0;
    pthread_mutex_lock(&hlock);
    if (o->owner == GetCurrentThreadId() && --o->count == 0) { o->owner = 0; pthread_cond_broadcast(&hcond); }
    pthread_mutex_unlock(&hlock);
    return 1;
}
W(CreateSemaphoreW)(u64 sa, u64 initial, u64 max, u64 name)
{
    u64 h = h_new(H_SEM); hobj_t* o = h_get(h); o->count = (long)(int32_t)initial; o->max = (long)(int32_t)max; return h;
}
W(ReleaseSemaphore)(u64 h, u64 n, u64 prev)
{
    hobj_t* o = h_get(h); if (!o) return 0;
    pthread_mutex_lock(&hlock);
    if (prev) *(int32_t*)prev = (int32_t)o->count;
    o->count += (long)(int32_t)n;
    pthread_cond_broadcast(&hcond);
    pthread_mutex_unlock(&hlock);
    return 1;
}

// with hlock held
static int is_signaled(hobj_t* o, u64 me)
{
    switch (o->type)
    {
    case H_EVENT: return o->signaled;
    case H_SEM: return o->count > 0;
    case H_MUTEX: return o->owner == 0 || o->owner == me;
    case H_THREAD: return o->thr && o->thr->done;
    case H_PROCESS: return 0;
    default: return 1;
    }
}
static void consume(hobj_t* o, u64 me)
{
    if (o->type == H_EVENT && !o->manual) o->signaled = 0;
    else if (o->type == H_SEM) o->count--;
    else if (o->type == H_MUTEX) { o->owner = me; o->count++; }
}

static int run_apcs(thread_obj_t* th)
{
    int ran = 0;
    for (;;)
    {
        pthread_mutex_lock(&hlock);
        struct apc* a = th->apcs;
        if (a) th->apcs = a->next;
        pthread_mutex_unlock(&hlock);
        if (!a) break;
        bx_call((void*)a->fn, 1, a->data);
        free(a); ran = 1;
    }
    return ran;
}

static void deadline(struct timespec* ts, u32 ms)
{
    clock_gettime(CLOCK_REALTIME, ts);
    ts->tv_sec += ms / 1000; ts->tv_nsec += (long)(ms % 1000) * 1000000;
    if (ts->tv_nsec >= 1000000000) { ts->tv_sec++; ts->tv_nsec -= 1000000000; }
}

static u64 wait_multi(u32 n, const u64* hs, int all, u32 ms, int alertable)
{
    teb_t* t = cur_teb(); u64 me = t ? t->tid : gettid_();
    thread_obj_t* th = t ? t->thr : NULL;
    struct timespec ts; if (ms != INFINITE) deadline(&ts, ms);
    for (;;)
    {
        if (alertable && th && run_apcs(th)) return WAIT_IO_COMPLETION;
        pthread_mutex_lock(&hlock);
        int ready = all ? 1 : 0, which = -1;
        for (u32 i = 0; i < n; i++)
        {
            hobj_t* o = h_get(hs[i]);
            int s = o ? is_signaled(o, me) : 1;
            if (all) ready &= s;
            else if (s) { ready = 1; which = i; break; }
        }
        if (ready)
        {
            if (all) { for (u32 i = 0; i < n; i++) { hobj_t* o = h_get(hs[i]); if (o) consume(o, me); } which = 0; }
            else { hobj_t* o = h_get(hs[which]); if (o) consume(o, me); }
            pthread_mutex_unlock(&hlock);
            return WAIT_OBJECT_0 + which;
        }
        if (alertable && th && th->apcs) { pthread_mutex_unlock(&hlock); continue; }
        int rc = (ms == INFINITE) ? pthread_cond_wait(&hcond, &hlock) : pthread_cond_timedwait(&hcond, &hlock, &ts);
        pthread_mutex_unlock(&hlock);
        if (rc == ETIMEDOUT) return WAIT_TIMEOUT;
    }
}
W(WaitForSingleObjectEx)(u64 h, u64 ms, u64 alertable) { return wait_multi(1, &h, 0, (u32)ms, (int)alertable); }
W(WaitForMultipleObjectsEx)(u64 n, u64 hs, u64 all, u64 ms, u64 alertable) { return wait_multi((u32)n, (const u64*)hs, (int)all, (u32)ms, (int)alertable); }
W(SleepEx)(u64 ms, u64 alertable)
{
    if (alertable) { u64 r = wait_multi(0, NULL, 0, (u32)ms, 1); return r == WAIT_IO_COMPLETION ? WAIT_IO_COMPLETION : 0; }
    if ((u32)ms == INFINITE) for (;;) pause();
    struct timespec ts = {(u32)ms / 1000, ((u32)ms % 1000) * 1000000L}; nanosleep(&ts, NULL);
    return 0;
}
W(Sleep)(u64 ms) { if ((u32)ms == 0) sched_yield(); else SleepEx(ms, 0); return 0; }
W(QueueUserAPC)(u64 fn, u64 h, u64 data)
{
    hobj_t* o = h_get(h); if (!o || !o->thr) return 0;
    struct apc* a = malloc(sizeof *a); a->fn = fn; a->data = data;
    pthread_mutex_lock(&hlock);
    a->next = NULL; struct apc** p = &o->thr->apcs; while (*p) p = &(*p)->next; *p = a;
    pthread_cond_broadcast(&hcond);
    pthread_mutex_unlock(&hlock);
    return 1;
}

// ---------------- SRW locks (in-place: 0 free, -1 writer, >0 readers) ----------------
W(InitializeSRWLock)(u64 p) { *(int32_t*)p = 0; return 0; }
W(AcquireSRWLockExclusive)(u64 p)
{
    _Atomic int32_t* s = (_Atomic int32_t*)p;
    for (;;) { int32_t z = 0; if (atomic_compare_exchange_weak(s, &z, -1)) return 0; futex((void*)s, FUTEX_WAIT_PRIVATE, z, NULL); }
}
W(ReleaseSRWLockExclusive)(u64 p) { atomic_store((_Atomic int32_t*)p, 0); futex((void*)p, FUTEX_WAKE_PRIVATE, INT_MAX, NULL); return 0; }
W(AcquireSRWLockShared)(u64 p)
{
    _Atomic int32_t* s = (_Atomic int32_t*)p;
    for (;;) { int32_t v = atomic_load(s); if (v >= 0) { if (atomic_compare_exchange_weak(s, &v, v + 1)) return 0; } else futex((void*)s, FUTEX_WAIT_PRIVATE, v, NULL); }
}
W(ReleaseSRWLockShared)(u64 p) { if (atomic_fetch_sub((_Atomic int32_t*)p, 1) == 1) futex((void*)p, FUTEX_WAKE_PRIVATE, INT_MAX, NULL); return 0; }

// ---------------- critical sections (40 bytes: dbg, lock, rec, owner, sem, spin) ----------------
typedef struct { u64 dbg; int32_t lock; int32_t rec; u64 owner; u64 sem; u64 spin; } cs_t;
W(InitializeCriticalSection)(u64 p) { memset((void*)p, 0, sizeof(cs_t)); return 1; }
W(InitializeCriticalSectionEx)(u64 p, u64 spin, u64 fl) { return InitializeCriticalSection(p); }
W(InitializeCriticalSectionAndSpinCount)(u64 p, u64 spin) { return InitializeCriticalSection(p); }
W(DeleteCriticalSection)(u64 p) { return 0; }
static void cs_lock(cs_t* c)
{
    _Atomic int32_t* l = (_Atomic int32_t*)&c->lock;
    int32_t z = 0;
    if (atomic_compare_exchange_strong(l, &z, 1)) return;
    while (atomic_exchange(l, 2) != 0) futex((void*)l, FUTEX_WAIT_PRIVATE, 2, NULL);
}
static void cs_unlock(cs_t* c)
{
    _Atomic int32_t* l = (_Atomic int32_t*)&c->lock;
    if (atomic_exchange(l, 0) == 2) futex((void*)l, FUTEX_WAKE_PRIVATE, 1, NULL);
}
W(EnterCriticalSection)(u64 p)
{
    cs_t* c = (cs_t*)p; u64 me = cur_teb()->tid;
    if (c->owner == me) { c->rec++; return 0; }
    cs_lock(c); c->owner = me; c->rec = 1; return 0;
}
W(LeaveCriticalSection)(u64 p)
{
    cs_t* c = (cs_t*)p;
    if (--c->rec == 0) { c->owner = 0; cs_unlock(c); }
    return 0;
}

// ---------------- condition variables (32-bit sequence) ----------------
W(InitializeConditionVariable)(u64 p) { *(u64*)p = 0; return 0; }
W(WakeConditionVariable)(u64 p) { atomic_fetch_add((_Atomic int32_t*)p, 1); futex((void*)p, FUTEX_WAKE_PRIVATE, 1, NULL); return 0; }
W(WakeAllConditionVariable)(u64 p) { atomic_fetch_add((_Atomic int32_t*)p, 1); futex((void*)p, FUTEX_WAKE_PRIVATE, INT_MAX, NULL); return 0; }
W(SleepConditionVariableCS)(u64 cv, u64 csp, u64 ms)
{
    cs_t* c = (cs_t*)csp;
    int32_t seq = atomic_load((_Atomic int32_t*)cv);
    int32_t rec = c->rec; u64 owner = c->owner;
    c->rec = 0; c->owner = 0; cs_unlock(c);
    struct timespec ts = {(u32)ms / 1000, ((u32)ms % 1000) * 1000000L};
    long r = futex((void*)cv, FUTEX_WAIT_PRIVATE, seq, (u32)ms == INFINITE ? NULL : &ts);
    int e = errno;
    cs_lock(c); c->owner = owner; c->rec = rec;
    if (r < 0 && e == ETIMEDOUT) { set_last_error(ERROR_TIMEOUT); return 0; }
    return 1;
}

// ---------------- baselib semaphores ----------------
typedef struct { _Atomic int32_t count; } bsem_t;
W(Baselib_SystemSemaphore_Create)(void) { return (u64)calloc(1, sizeof(bsem_t)); }
W(Baselib_SystemSemaphore_Free)(u64 h) { free((void*)h); return 0; }
W(Baselib_SystemSemaphore_Release)(u64 h, u64 n)
{
    bsem_t* s = (bsem_t*)h; atomic_fetch_add(&s->count, (int32_t)n);
    futex((void*)&s->count, FUTEX_WAKE_PRIVATE, (int)n, NULL); return 0;
}
static int bsem_take(bsem_t* s, const struct timespec* ts)
{
    for (;;)
    {
        int32_t v = atomic_load(&s->count);
        if (v > 0) { if (atomic_compare_exchange_weak(&s->count, &v, v - 1)) return 1; continue; }
        if (futex((void*)&s->count, FUTEX_WAIT_PRIVATE, v, ts) < 0 && errno == ETIMEDOUT) return 0;
    }
}
W(Baselib_SystemSemaphore_Acquire)(u64 h) { bsem_take((bsem_t*)h, NULL); return 0; }
W(Baselib_SystemSemaphore_TryTimedAcquire)(u64 h, u64 ms)
{
    struct timespec ts = {(u32)ms / 1000, ((u32)ms % 1000) * 1000000L};
    return bsem_take((bsem_t*)h, &ts);
}
W(Baselib_Thread_GetCurrentThreadId)(void) { return GetCurrentThreadId(); }

#define E(n) {"KERNEL32.dll", #n, (void*)n, 0}
#define B(n, mangled) {"baselib.dll", mangled, (void*)n, 0}
bx_import_t shim_core_table[] = {
    E(CreateThread), E(ResumeThread), E(SuspendThread), E(GetThreadContext), E(GetExitCodeThread),
    E(GetCurrentThread), E(GetCurrentProcess), E(GetCurrentThreadId), E(GetCurrentProcessId),
    E(SetThreadPriority), E(GetThreadPriority), E(SwitchToThread), E(DuplicateHandle), E(CloseHandle),
    E(TlsAlloc), E(TlsFree), E(TlsGetValue), E(TlsSetValue), E(GetLastError), E(SetLastError),
    E(CreateEventW), E(SetEvent), E(ResetEvent), E(CreateMutexW), E(ReleaseMutex), E(CreateSemaphoreW), E(ReleaseSemaphore),
    E(WaitForSingleObjectEx), E(WaitForMultipleObjectsEx), E(SleepEx), E(Sleep), E(QueueUserAPC),
    E(InitializeSRWLock), E(AcquireSRWLockExclusive), E(ReleaseSRWLockExclusive), E(AcquireSRWLockShared), E(ReleaseSRWLockShared),
    E(InitializeCriticalSection), E(InitializeCriticalSectionEx), E(InitializeCriticalSectionAndSpinCount), E(DeleteCriticalSection),
    E(EnterCriticalSection), E(LeaveCriticalSection),
    E(InitializeConditionVariable), E(WakeConditionVariable), E(WakeAllConditionVariable), E(SleepConditionVariableCS),
    B(Baselib_SystemSemaphore_Create, "?Baselib_SystemSemaphore_Create@il2cpp_baselib@@YA?AUBaselib_SystemSemaphore_Handle@1@XZ"),
    B(Baselib_SystemSemaphore_Free, "?Baselib_SystemSemaphore_Free@il2cpp_baselib@@YAXUBaselib_SystemSemaphore_Handle@1@@Z"),
    B(Baselib_SystemSemaphore_Release, "?Baselib_SystemSemaphore_Release@il2cpp_baselib@@YAXUBaselib_SystemSemaphore_Handle@1@I@Z"),
    B(Baselib_SystemSemaphore_Acquire, "?Baselib_SystemSemaphore_Acquire@il2cpp_baselib@@YAXUBaselib_SystemSemaphore_Handle@1@@Z"),
    B(Baselib_SystemSemaphore_TryTimedAcquire, "?Baselib_SystemSemaphore_TryTimedAcquire@il2cpp_baselib@@YA_NUBaselib_SystemSemaphore_Handle@1@I@Z"),
    B(Baselib_Thread_GetCurrentThreadId, "?Baselib_Thread_GetCurrentThreadId@il2cpp_baselib@@YA_JXZ"),
    {NULL, NULL, NULL, 0}
};
