#pragma once
#include <stdint.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include "bx.h"

typedef uint64_t u64;
typedef uint32_t u32;
typedef uint16_t WCHAR16;
#define W(name) static u64 name

#define TRUE_ 1
#define INVALID_HANDLE ((u64)-1)
#define ERROR_FILE_NOT_FOUND 2
#define ERROR_PATH_NOT_FOUND 3
#define ERROR_INVALID_HANDLE 6
#define ERROR_NO_MORE_FILES 18
#define ERROR_INSUFFICIENT_BUFFER 122
#define ERROR_ALREADY_EXISTS 183
#define ERROR_ENVVAR_NOT_FOUND 203
#define ERROR_NOT_SUPPORTED 50
#define ERROR_TIMEOUT 1460
#define WAIT_OBJECT_0 0
#define WAIT_TIMEOUT 0x102
#define WAIT_IO_COMPLETION 0xC0
#define WAIT_FAILED 0xFFFFFFFF
#define INFINITE 0xFFFFFFFF

// fake TEB, laid out at the offsets Windows x64 code reads through GS
typedef struct teb {
    u64 exception_list;      // 0x00
    u64 stack_base;          // 0x08
    u64 stack_limit;         // 0x10
    u64 sub_system_tib;      // 0x18
    u64 fiber_data;          // 0x20
    u64 arbitrary;           // 0x28
    u64 self;                // 0x30
    u64 env_ptr;             // 0x38
    u64 pid;                 // 0x40
    u64 tid;                 // 0x48
    u64 rpc;                 // 0x50
    u64 tls_pointer;         // 0x58 ThreadLocalStoragePointer
    u64 peb;                 // 0x60
    u32 last_error;          // 0x68
    uint8_t pad[0x1480 - 0x6C];
    u64 tls_slots[64];       // 0x1480
    uint8_t pad2[0x1780 - 0x1680];
    u64 tls_expansion;       // 0x1780
    // native-side bookkeeping after the Windows-visible part
    struct thread_obj* thr;
    void* emu;
} teb_t;

void shim_note_stack(void* lo, void* hi);
teb_t* cur_teb(void);
void set_last_error(u32 e);

// handles
enum htype { H_FREE, H_EVENT, H_MUTEX, H_SEM, H_THREAD, H_FILE, H_MAPPING, H_FIND, H_PROCESS };
typedef struct hobj {
    int type, refs;
    // sync objects
    int manual, signaled;    // event
    long count, max;         // semaphore / mutex recursion
    u64 owner;               // mutex owner tid
    // thread
    struct thread_obj* thr;
    // file / mapping / find
    int fd;
    u64 size;
    void* dir; char* pattern; char* dirpath;
} hobj_t;
u64 h_new(int type);
hobj_t* h_get(u64 h);
void h_close(u64 h);

typedef struct thread_obj {
    u64 handle;
    u64 tid;
    void* emu;
    teb_t* teb;
    u64 start, param;
    int suspended, done;
    u32 exit_code;
    // APC queue
    struct apc { u64 fn, data; struct apc* next; } *apcs;
    // GC suspension (signal based)
    volatile int32_t scount, sgen, sack;
    u64 sregs[16], srip;
    void* attach_stack; int gone;   // attached native thread: its x86 stack; rounds of exit destructors seen
    uint8_t* stack_lo; size_t x86_size, total_size;   // shared block: x86 stack below native stack
} thread_obj_t;

// strings
size_t wlen(const WCHAR16* s);
char* w2u(const WCHAR16* s, long n);              // malloc'd UTF-8
size_t u2w(const char* s, WCHAR16* out, size_t cap);   // returns chars written (no NUL)
WCHAR16* u2w_dup(const char* s);
char* map_path(const WCHAR16* wpath);              // Windows path -> Android path (malloc'd)
/** Redirects Windows paths under win_prefix (e.g. C:\Users\Player\AppData\Local\KeepDriving) to real_dir. */
void shim_set_redirect(const char* win_prefix, const char* real_dir);

// tables
extern bx_import_t shim_core_table[], shim_misc_table[], shim_seh_table[], shim_extra_table[];
