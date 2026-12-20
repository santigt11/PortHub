// Embedding layer for Box64 (M1): init inside an existing process, register x86 code,
// call x86 (Windows x64 ABI), give x86 code callable addresses for native functions,
// per-thread emulator with its own stack and GS base (fake TEB).
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <string.h>
#include <stdarg.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <dlfcn.h>
#include "core.h"
#include "debug.h"
#include "x64emu.h"
#include "emu/x64emu_private.h"
#include "box64context.h"
#include "bridge.h"
#include "callback.h"
#include "custommem.h"
#include "regs.h"
#include "box64cpu.h"
#include "box64cpu_util.h"
#include "dynablock.h"
#include <setjmp.h>
#include <ucontext.h>
#include "bx.h"

extern char** environ;

static char* fake_env[512];
static uintptr_t auxv_copy[256];
// The thread that calls bx_init runs x64 code on Box64's own stack, separate from its native pthread
// stack. Boehm GC scans from the x64 RSP up to TEB.StackBase, so roots held in native frames (Unity
// deserialising managed objects, for example) were invisible and those objects could be collected
// mid-construction. Move the main x64 stack into the unused lower part of that same pthread stack:
// the whole range up to the native stack top is then mapped and scanned.
static uintptr_t main_stack_lo, main_stack_hi;
const char* loader_cfg(const char* key);

static int find_rw_mapping(uintptr_t addr, uintptr_t* out_lo, uintptr_t* out_hi)
{
    FILE* f = fopen("/proc/self/maps", "r");
    if (!f) return 0;
    char line[512]; int found = 0;
    while (fgets(line, sizeof line, f))
    {
        unsigned long lo, hi; char perms[8];
        if (sscanf(line, "%lx-%lx %7s", &lo, &hi, perms) == 3 && perms[0] == 'r' && perms[1] == 'w'
            && addr >= lo && addr < hi)
        {
            *out_lo = lo; *out_hi = hi; found = 1; break;
        }
    }
    fclose(f);
    return found;
}

static int pick_thread_xstack(uintptr_t sp, size_t max_stack, uintptr_t* out_xlo, uintptr_t* out_xsize, uintptr_t* out_nlo, uintptr_t* out_nhi)
{
    uintptr_t lo = 0, hi = 0;
    if (!find_rw_mapping(sp, &lo, &hi)) return 0;
    size_t total = hi - lo;
    size_t xsize = total / 2;
    if (xsize > max_stack) xsize = max_stack;
    uintptr_t xlo = (lo + 0xfff + 0x1000) & ~(uintptr_t)0xfff;       // leave one page at the bottom
    uintptr_t max_top = (sp > 0x20000 ? sp - 0x10000 : sp) & ~(uintptr_t)0xfff;   // keep 64 KB away from current ARM frames
    if (xlo + xsize > max_top) xsize = max_top > xlo ? max_top - xlo : 0;
    xsize &= ~(size_t)0xfff;
    if (xsize < (64u << 10)) return 0;
    *out_xlo = xlo; *out_xsize = xsize; *out_nlo = lo; *out_nhi = hi;
    return 1;
}

static void rebase_main_stack(x64emu_t* emu)
{
    const char* off = loader_cfg("xstack");
    if (off && !strcmp(off, "off")) { fprintf(stderr, "[shim] main x64 stack: keeping Box64's stack\n"); return; }
    uintptr_t sp = (uintptr_t)__builtin_frame_address(0), xlo = 0, xsize = 0, lo = 0, hi = 0;
    if (!pick_thread_xstack(sp, 4u << 20, &xlo, &xsize, &lo, &hi))
    {
        fprintf(stderr, "[shim] main x64 stack: native stack too small or not found (sp %lx)\n", (unsigned long)sp);
        return;
    }
    emu->init_stack = (void*)xlo;
    emu->size_stack = (uint32_t)xsize;
    emu->regs[_SP].q[0] = (xlo + xsize) & ~(uintptr_t)15;
    main_stack_lo = lo; main_stack_hi = hi;
    fprintf(stderr, "[shim] main stack: native %lx-%lx (%zu KB), x64 %lx-%lx (%zu KB)\n",
        (unsigned long)lo, (unsigned long)hi, (hi - lo) >> 10,
        (unsigned long)xlo, (unsigned long)(xlo + xsize), xsize >> 10);
}

// A native (non-Box64) thread that calls into the game for the first time gets its x64 stack in the
// lower part of its own pthread stack, for the same GC reason as the main thread.
int bx_thread_setup_native(size_t max_stack, void** stack_lo, void** stack_hi, void** native_lo, void** native_hi)
{
    if (thread_get_emu_no_create()) { *stack_lo = *stack_hi = *native_lo = *native_hi = NULL; return 1; }
    uintptr_t sp = (uintptr_t)__builtin_frame_address(0), xlo = 0, xsize = 0, lo = 0, hi = 0;
    if (!pick_thread_xstack(sp, max_stack, &xlo, &xsize, &lo, &hi)) return 0;
    x64emu_t* emu = NewX64Emu(my_context, my_context->exit_bridge, xlo, xsize, 0);
    SetupX64Emu(emu, NULL);
    thread_set_emu(emu);
    static int nlog;
    if (nlog++ < 12)
        fprintf(stderr, "[shim] attached thread stack: native %lx-%lx (%zu KB), x64 %lx-%lx (%zu KB)\n",
            (unsigned long)lo, (unsigned long)hi, (hi - lo) >> 10,
            (unsigned long)xlo, (unsigned long)(xlo + xsize), xsize >> 10);
    *stack_lo = (void*)xlo; *stack_hi = (void*)(xlo + xsize);
    *native_lo = (void*)lo; *native_hi = (void*)hi;
    return 1;
}

int bx_init(const char* stub_path)
{
    static char argbuf[1024];
    static const char* argv[3];
    Dl_info di; const char* self = "/proc/self/exe";
    if (dladdr((void*)bx_init, &di) && di.dli_fname) self = di.dli_fname;
    size_t l0 = strlen(self) + 1;
    memcpy(argbuf, self, l0);
    strncpy(argbuf + l0, stub_path, sizeof(argbuf) - l0 - 1);
    argv[0] = argbuf; argv[1] = argbuf + l0; argv[2] = NULL;

    int n = 0;
    for (char** e = environ; e && *e && n < 400; e++) fake_env[n++] = *e;
    fake_env[n++] = NULL;
    int fd = open("/proc/self/auxv", O_RDONLY);
    ssize_t got = fd >= 0 ? read(fd, auxv_copy, sizeof(auxv_copy) - 16) : 0;
    if (fd >= 0) close(fd);
    if (got < 0) got = 0;
    memcpy(&fake_env[n], auxv_copy, got);

    char** saved = environ;
    environ = fake_env;
    x64emu_t* emu = NULL; elfheader_t* elf = NULL;
    int r = initialize(2, argv, fake_env, &emu, &elf, 0);
    environ = saved;
    if (!r && emu) rebase_main_stack(emu);
    return r;
}

void bx_register_code(void* p, size_t len, int prot)
{
    if (prot & PROT_EXEC) addDBFromAddressRange((uintptr_t)p, len);
    else cleanDBFromAddressRange((uintptr_t)p, len, 0);
    setProtection_mmap((uintptr_t)p, len, prot);
}

// ---- native -> x86 calls with resumable levels ----
// Each call records a level. An exception unwind that lands in a frame owned by an outer level
// loads the target context into the emulator and siglongjmps to that level, which keeps running.
typedef struct bx_level {
    sigjmp_buf jb;
    uint64_t rsp_entry;        // x86 RSP right after the exit-bridge return address was pushed
    JUMPBUFF* emu_jmpbuf;
    const void* parent_ctx;    // CONTEXT the unwinder continues with past this level's exit bridge
    struct bx_level* prev;
} bx_level_t;
static __thread bx_level_t* bx_top;
static __thread int bx_in_shim;     // >0 while a shim function called from x86 is running

#define CTX_RIP 0xF8
#define CTX_REGS 0x78
#define CTX_EFLAGS 0x44
#define CTX_MXCSR 0x34
#define CTX_XMM 0x1A0

static uint64_t call_level(const void* parent_ctx, void* fn, int nargs, const uint64_t* a)
{
    x64emu_t* emu = thread_get_emu();
    uint64_t old_rsp = R_RSP, old_rbx = R_RBX, old_rdi = R_RDI, old_rsi = R_RSI, old_rbp = R_RBP, old_rip = R_RIP;
    uint64_t old_r12 = R_R12, old_r13 = R_R13, old_r14 = R_R14, old_r15 = R_R15;
    x64flags_t old_eflags = emu->eflags;
    int stackn = nargs > 4 ? nargs - 4 : 0;
    R_RSP &= ~15ull;
    R_RSP -= ((stackn + 1) & ~1) * 8;       // keep RSP 16-aligned at the call
    uint64_t* p = (uint64_t*)R_RSP;
    int nn[] = {_CX, _DX, _R8, _R9};
    for (int i = 0; i < nargs; i++) { if (i < 4) emu->regs[nn[i]].q[0] = a[i]; else *p++ = a[i]; }
    R_RSP -= 32;                             // shadow area
    PushExit(emu);
    R_RIP = (uintptr_t)fn;
    int saved_in_shim = bx_in_shim; bx_in_shim = 0;
    volatile bx_level_t L;
    L.rsp_entry = R_RSP; L.emu_jmpbuf = emu->jmpbuf; L.parent_ctx = parent_ctx; L.prev = bx_top;
    bx_top = (bx_level_t*)&L;
    if (sigsetjmp(((bx_level_t*)&L)->jb, 0))
    {
        emu = thread_get_emu();
        emu->jmpbuf = L.emu_jmpbuf;
        bx_top = (bx_level_t*)&L;
        bx_in_shim = 0;
    }
    emu->quit = 0;
    emu->df = d_none;
    EmuRun(emu, 1, 0);
    emu->quit = 0;
    emu->df = d_none;
    bx_top = L.prev;
    bx_in_shim = saved_in_shim;
    uint64_t ret = R_RAX;
    emu->eflags = old_eflags;
    R_RBX = old_rbx; R_RDI = old_rdi; R_RSI = old_rsi; R_RBP = old_rbp; R_RSP = old_rsp; R_RIP = old_rip;
    R_R12 = old_r12; R_R13 = old_r13; R_R14 = old_r14; R_R15 = old_r15;
    return ret;
}

uint64_t bx_call(void* fn, int nargs, ...)
{
    uint64_t a[12] = {0};
    va_list va; va_start(va, nargs);
    for (int i = 0; i < nargs && i < 12; i++) a[i] = va_arg(va, uint64_t);
    va_end(va);
    return call_level(NULL, fn, nargs, a);
}
uint64_t bx_call_ctx(const void* parent_ctx, void* fn, int nargs, ...)
{
    uint64_t a[12] = {0};
    va_list va; va_start(va, nargs);
    for (int i = 0; i < nargs && i < 12; i++) a[i] = va_arg(va, uint64_t);
    va_end(va);
    return call_level(parent_ctx, fn, nargs, a);
}

uint64_t bx_exit_bridge(void) { return my_context->exit_bridge; }

// unwinder reached an exit bridge with this RSP (return address already popped): which context continues?
const void* bx_level_parent(uint64_t rsp)
{
    for (bx_level_t* l = bx_top; l; l = l->prev)
        if (l->rsp_entry + 8 == rsp) return l->parent_ctx;
    return NULL;
}

static void ctx_from_emu(x64emu_t* emu, uint8_t* c)
{
    memset(c, 0, 0x4D0);
    *(uint32_t*)(c + 0x30) = 0x10001F;       // CONTEXT_ALL (amd64)
    *(uint32_t*)(c + CTX_MXCSR) = emu->mxcsr.x32;
    *(uint16_t*)(c + 0x38) = 0x33; *(uint16_t*)(c + 0x42) = 0x2b;
    *(uint32_t*)(c + CTX_EFLAGS) = (uint32_t)emu->eflags.x64;
    for (int i = 0; i < 16; i++) *(uint64_t*)(c + CTX_REGS + 8 * i) = emu->regs[i].q[0];
    for (int i = 0; i < 16; i++) memcpy(c + CTX_XMM + 16 * i, &emu->xmm[i], 16);
    *(uint32_t*)(c + 0x100 + 0x18) = emu->mxcsr.x32;   // FltSave.MxCsr
}

// context of the x86 code that called the current import bridge, as of its return
void bx_capture(void* ctx)
{
    x64emu_t* emu = thread_get_emu();
    uint8_t* c = ctx;
    ctx_from_emu(emu, c);
    *(uint64_t*)(c + CTX_RIP) = *(uint64_t*)R_RSP;
    *(uint64_t*)(c + CTX_REGS + 8 * _SP) = R_RSP + 8;
}

// load a CONTEXT into the emulator and continue x86 execution there. Never returns.
void bx_resume(const void* ctx)
{
    const uint8_t* c = ctx;
    x64emu_t* emu = thread_get_emu();
    uint64_t rsp = *(const uint64_t*)(c + CTX_REGS + 8 * _SP);
    bx_level_t* l = bx_top;
    while (l && l->rsp_entry <= rsp) l = l->prev;
    if (!l) { fprintf(stderr, "[bx] resume target rsp %p is outside every level\n", (void*)rsp); abort(); }
    for (int i = 0; i < 16; i++) emu->regs[i].q[0] = *(const uint64_t*)(c + CTX_REGS + 8 * i);
    for (int i = 0; i < 16; i++) memcpy(&emu->xmm[i], c + CTX_XMM + 16 * i, 16);
    emu->eflags.x64 = *(const uint32_t*)(c + CTX_EFLAGS) | 2;
    R_RIP = *(const uint64_t*)(c + CTX_RIP);
    emu->df = d_none;
    bx_top = l;
    siglongjmp(l->jb, 1);
}

// GC suspension, called from the suspend signal handler. Returns 0 if this is not a safe point
// (the thread may hold a Box64 lock: interpreter, block compiler, bridge glue) so the caller retries.
// Safe points: inside a dynarec block (x86 regs live in x10..x25), inside a shim call (emulator
// struct current), or outside any x86 call. *rsp is where the GC should start scanning.
int bx_suspend_regs(void* ucv, uint64_t* r16, uint64_t* rip, uint64_t* rsp, uint64_t handler_sp)
{
    ucontext_t* uc = ucv;
    x64emu_t* emu = thread_get_emu_no_create();
    if (!emu || !bx_top)
    {
        if (emu) { for (int i = 0; i < 16; i++) r16[i] = emu->regs[i].q[0]; *rip = emu->ip.q[0]; }
        *rsp = handler_sp;
        return 1;
    }
    if (FindDynablockFromNativeAddress((void*)uc->uc_mcontext.pc))
    {
        for (int i = 0; i < 16; i++) r16[i] = uc->uc_mcontext.regs[10 + i];
        *rip = uc->uc_mcontext.regs[27];
        *rsp = r16[_SP];
        return 2;
    }
    if (bx_in_shim > 0)
    {
        for (int i = 0; i < 16; i++) r16[i] = emu->regs[i].q[0];
        *rip = emu->ip.q[0];
        *rsp = r16[_SP];
        return 3;
    }
    return 0;
}

// x86 -> native for imports: Windows x64 integer args (rcx, rdx, r8, r9, then the stack
// after 32 bytes of shadow space). Up to 12 args; extra ones are harmless reads.
typedef uint64_t (*nat12_t)(uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t,
                            uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t);
int bx_trace_imports = 1;
static void wImp(x64emu_t* emu, uintptr_t fnc)
{
    bx_import_t* im = (bx_import_t*)fnc;
    uint64_t* sp = (uint64_t*)R_RSP;      // [0] = return address, [1..4] shadow, [5..] args 5+
    if (!im->fn)
    {
        if (!im->calls++) fprintf(stderr, "[shim] UNIMPLEMENTED %s!%s (ret %p)\n", im->dll, im->name, (void*)sp[0]);
        R_RAX = 0;
        return;
    }
    if (!im->calls++ && bx_trace_imports) fprintf(stderr, "[shim] first call %s\n", im->name);
    bx_in_shim++;
    uint64_t r = ((nat12_t)im->fn)(R_RCX, R_RDX, R_R8, R_R9, sp[5], sp[6], sp[7], sp[8], sp[9], sp[10], sp[11], sp[12]);
    bx_in_shim--;
    R_RAX = r;
}

// generic x86-callable bridge with a C handler that reads/writes the emulator registers itself
typedef struct { void (*h)(void* emu, void* data); void* data; } bx_cb_t;
static void wCb(x64emu_t* emu, uintptr_t fnc)
{
    bx_cb_t* c = (bx_cb_t*)fnc;
    bx_in_shim++;
    c->h(emu, c->data);
    bx_in_shim--;
}
void* bx_bridge_cb(void (*h)(void* emu, void* data), void* data, const char* name)
{
    bx_cb_t* c = malloc(sizeof *c); c->h = h; c->data = data;
    return (void*)AddBridge(my_context->system, wCb, c, 0, name);
}
uint64_t* bx_emu_gpr(void* emu) { return &((x64emu_t*)emu)->regs[0].q[0]; }    // x86 order, 8 bytes each
uint8_t* bx_emu_xmm(void* emu) { return (uint8_t*)&((x64emu_t*)emu)->xmm[0]; }  // 16 bytes each

// emulator for this thread on a caller-provided x86 stack (stack sharing: placed right below the native stack)
void bx_thread_setup_on(void* lo, size_t size)
{
    setProtection_stack((uintptr_t)lo, size, PROT_READ | PROT_WRITE);
    x64emu_t* emu = NewX64Emu(my_context, my_context->exit_bridge, (uintptr_t)lo, size, 0);
    SetupX64Emu(emu, NULL);
    thread_set_emu(emu);
}

void* bx_import_bridge(bx_import_t* im)
{
    return (void*)AddBridge(my_context->system, wImp, im, 0, im->name);
}

// A native thread that will run x86 code: own emulator, own x86 stack. *stack_lo may name a stack of that size
// to use again. The emulator doesn't own the stack (last argument 0): the GC can still look at it after the
// thread has ended, so it must never be unmapped with the thread.
void bx_thread_setup(size_t stacksize, void** stack_lo, void** stack_hi)
{
    if (thread_get_emu_no_create()) { *stack_lo = *stack_hi = NULL; return; }
    void* stack = *stack_lo ? *stack_lo : mmap(NULL, stacksize, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    setProtection_stack((uintptr_t)stack, stacksize, PROT_READ | PROT_WRITE);
    x64emu_t* emu = NewX64Emu(my_context, my_context->exit_bridge, (uintptr_t)stack, stacksize, 0);
    SetupX64Emu(emu, NULL);
    thread_set_emu(emu);
    *stack_lo = stack; *stack_hi = (char*)stack + stacksize;
}

void bx_main_stack(void** lo, void** hi)
{
    if (main_stack_lo && main_stack_hi) { *lo = (void*)main_stack_lo; *hi = (void*)main_stack_hi; return; }
    *lo = my_context->stack; *hi = (char*)my_context->stack + my_context->stacksz;
}

void bx_set_gs(void* teb)
{
    x64emu_t* emu = thread_get_emu();
    emu->segs[_GS] = 0;
    emu->segs_offs[_GS] = (uintptr_t)teb;
}

// x86 register snapshot of another thread's emulator (valid while it sits in a native call).
void bx_get_regs(void* emuv, uint64_t* r16, uint64_t* rip)
{
    x64emu_t* emu = (x64emu_t*)emuv;
    for (int i = 0; i < 16; i++) r16[i] = emu->regs[i].q[0];
    *rip = emu->ip.q[0];
}
void* bx_current_emu(void) { return thread_get_emu(); }
