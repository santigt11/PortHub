#pragma once
#include <stdint.h>
#include <stddef.h>

typedef struct bx_import {
    const char* dll;
    const char* name;
    void* fn;          // native implementation, or NULL = unimplemented (logs, returns 0)
    int calls;
} bx_import_t;

int bx_init(const char* stub_path);
void bx_register_code(void* p, size_t len, int prot);
uint64_t bx_call(void* fn, int nargs, ...);
void* bx_import_bridge(bx_import_t* im);
void bx_thread_setup(size_t stacksize, void** stack_lo, void** stack_hi);
int bx_thread_setup_native(size_t max_stack, void** stack_lo, void** stack_hi, void** native_lo, void** native_hi);
void bx_main_stack(void** lo, void** hi);
void bx_set_gs(void* teb);
void bx_get_regs(void* emu, uint64_t* r16, uint64_t* rip);
void* bx_current_emu(void);
extern int bx_trace_imports;

// shim
bx_import_t* shim_lookup(const char* dll, const char* name);
void shim_thread_attach(int is_main);   // TEB + static TLS for the calling thread
void shim_set_image(uint8_t* base, size_t size, uint32_t tls_dir_rva);
const char* shim_root(void);
void shim_set_root(const char* root);
void shim_set_exe(const char* name);

// pe
typedef struct pe_image {
    uint8_t* base;
    size_t size;
    uint32_t entry_rva, export_rva, export_size, tls_rva, pdata_rva, pdata_size;
} pe_image_t;
int pe_load(const char* path, pe_image_t* img);
void* pe_export(pe_image_t* img, const char* name);

// M2: exceptions and suspension
uint64_t bx_call_ctx(const void* parent_ctx, void* fn, int nargs, ...);
uint64_t bx_exit_bridge(void);
const void* bx_level_parent(uint64_t rsp);
void bx_capture(void* ctx);
void bx_resume(const void* ctx) __attribute__((noreturn));
int bx_suspend_regs(void* uc, uint64_t* r16, uint64_t* rip, uint64_t* rsp, uint64_t handler_sp);
void bx_thread_setup_on(void* lo, size_t size);
#include <pthread.h>
int shim_spawn(void* (*fn)(void*), void* arg, pthread_t* out);
void seh_set_image(pe_image_t* img);

// M3: bridges with C handlers
void* bx_bridge_cb(void (*h)(void* emu, void* data), void* data, const char* name);
uint64_t* bx_emu_gpr(void* emu);
uint8_t* bx_emu_xmm(void* emu);
