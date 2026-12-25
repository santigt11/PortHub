// Minimal PE32+ loader: map sections, apply base relocations, bind imports to shim
// bridges, register code with Box64.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include "bx.h"

// Optional hook for imports that live in another guest PE module (DXVK's
// d3d11.dll imports dxgi.dll directly). Return an already callable x64 address.
void* kd_import_override(const char* dll, const char* name);
// Box64: register this PE as a named mapping so DynaCache can load/save its JIT blocks.
void RecordEnvMappings(uintptr_t addr, size_t length, int fd);
#define U16(p) (*(uint16_t*)(p))
#define U32(p) (*(uint32_t*)(p))
#define U64(p) (*(uint64_t*)(p))

int pe_load(const char* path, pe_image_t* img)
{
    int fd = open(path, O_RDONLY);
    if (fd < 0) { perror(path); return -1; }
    struct stat st; fstat(fd, &st);
    uint8_t* file = mmap(NULL, st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    uint8_t* nt = file + U32(file + 0x3C);
    if (U32(nt) != 0x4550) { fprintf(stderr, "not PE\n"); return -1; }
    uint16_t nsec = U16(nt + 6), optsz = U16(nt + 20);
    uint8_t* opt = nt + 24;
    if (U16(opt) != 0x20B) { fprintf(stderr, "not PE32+\n"); return -1; }
    uint64_t pref = U64(opt + 24);
    uint32_t imgsize = U32(opt + 56), hdrsize = U32(opt + 60);
    uint8_t* dd = opt + 112;      // data directories

    uint8_t* base = mmap((void*)pref, imgsize, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (base == MAP_FAILED) { perror("mmap image"); return -1; }
    fprintf(stderr, "[pe] %s: %u KB at %p (preferred %p)\n", path, imgsize / 1024, base, (void*)pref);
    memcpy(base, file, hdrsize);
    uint8_t* sh = opt + optsz;
    for (int i = 0; i < nsec; i++, sh += 40)
    {
        uint32_t vsz = U32(sh + 8), va = U32(sh + 12), rawsz = U32(sh + 16), rawptr = U32(sh + 20);
        uint32_t n = rawsz < vsz ? rawsz : vsz;
        if (n) memcpy(base + va, file + rawptr, n);
    }

    // base relocations
    int64_t delta = (int64_t)(base - (uint8_t*)pref);
    if (delta)
    {
        uint32_t rva = U32(dd + 5 * 8), sz = U32(dd + 5 * 8 + 4), off = 0, nrel = 0;
        while (off < sz)
        {
            uint32_t page = U32(base + rva + off), bsz = U32(base + rva + off + 4);
            for (uint32_t k = 8; k < bsz; k += 2)
            {
                uint16_t e = U16(base + rva + off + k);
                if ((e >> 12) == 10) { U64(base + page + (e & 0xFFF)) += delta; nrel++; }
                else if ((e >> 12) != 0) { fprintf(stderr, "[pe] reloc type %d\n", e >> 12); return -1; }
            }
            off += bsz;
        }
        fprintf(stderr, "[pe] %u relocations applied\n", nrel);
        U64(base + U32(base + 0x3C) + 24 + 24) = (uint64_t)base;  // ImageBase in mapped header
    }

    // imports
    uint32_t irva = U32(dd + 1 * 8);
    int nimp = 0, nmissing = 0;
    for (uint8_t* d = base + irva; U32(d + 12); d += 20)
    {
        const char* dll = (const char*)base + U32(d + 12);
        uint32_t ilt = U32(d) ? U32(d) : U32(d + 16), iat = U32(d + 16);
        for (int k = 0; U64(base + ilt + k * 8); k++)
        {
            uint64_t t = U64(base + ilt + k * 8);
            char ordname[32]; const char* name;
            if (t >> 63) { snprintf(ordname, sizeof ordname, "#%u", (unsigned)(t & 0xFFFF)); name = strdup(ordname); }
            else name = (const char*)base + (uint32_t)t + 2;
            uint64_t target = (uint64_t)kd_import_override(dll, name);
            if (!target) {
                bx_import_t* im = shim_lookup(dll, name);
                if (!im->fn) { nmissing++; if (getenv("M1_LIST_MISSING")) fprintf(stderr, "[pe] missing %s!%s\n", im->dll, im->name); }
                // MSVC-mangled variables ("@@3") are data imports: the IAT holds the variable's address
                target = (im->fn && strstr(name, "@@3")) ? (uint64_t)im->fn : (uint64_t)bx_import_bridge(im);
            }
            U64(base + iat + k * 8) = target;
            nimp++;
        }
    }
    fprintf(stderr, "[pe] %d imports bound, %d without an implementation\n", nimp, nmissing);

    // section protections, registered with Box64 so the dynarec tracks the code
    sh = opt + optsz;
    for (int i = 0; i < nsec; i++, sh += 40)
    {
        uint32_t vsz = U32(sh + 8), va = U32(sh + 12), ch = U32(sh + 36);
        size_t len = (vsz + 4095) & ~4095u;
        int prot = PROT_READ | ((ch & 0x80000000) ? PROT_WRITE : 0) | ((ch & 0x20000000) ? PROT_EXEC : 0);
        mprotect(base + va, len, prot);
        bx_register_code(base + va, len, prot);
    }

    // TLS directory holds VAs based on the preferred image base. If the image
    // was mapped elsewhere, rebase its start/end/index/callback pointers.
    uint32_t tls_rva = U32(dd + 9 * 8);
    if (tls_rva && delta) {
        uint8_t* tls = base + tls_rva;
        for (int f = 0; f < 4; ++f) {
            uint64_t* field = (uint64_t*)(tls + f * 8);
            if (*field) *field = (uint64_t)((int64_t)(*field - pref) + (int64_t)base);
        }
    }

    img->base = base; img->size = imgsize;
    img->entry_rva = U32(opt + 16);
    img->export_rva = U32(dd); img->export_size = U32(dd + 4);
    img->tls_rva = tls_rva;
    img->pdata_rva = U32(dd + 3 * 8); img->pdata_size = U32(dd + 3 * 8 + 4);
    // Name this image for Box64 so DynaCache can restore its JIT blocks next start.
    RecordEnvMappings((uintptr_t)base, imgsize, fd);
    close(fd);
    munmap(file, st.st_size);
    return 0;
}

void* pe_export(pe_image_t* img, const char* want)
{
    uint8_t* b = img->base; uint8_t* ed = b + img->export_rva;
    uint32_t nnames = U32(ed + 24), af = U32(ed + 28), an = U32(ed + 32), ao = U32(ed + 36);
    for (uint32_t i = 0; i < nnames; i++)
        if (!strcmp((const char*)b + U32(b + an + i * 4), want))
            return b + U32(b + af + U16(b + ao + i * 2) * 4);
    return NULL;
}
