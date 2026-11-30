/*
 * ff6_data_imports.c - FF6.exe imports DATA as well as functions: MSVCP120's vtables
 * (??_7basic_ios..., ??_7ios_base...), static members (?id@?$codecvt..., ?_BADOFF@std@@3_JB) and
 * MSVCR120's variables (_fmode, _commode, _acmdln). recomp_pe_bind puts a function-stub VA in
 * every IAT slot; for these the game reads or writes memory at that address instead of calling
 * it, so each gets a real block of guest memory here:
 *   - a vtable: 16 slots, each a self-naming stub ("<vtable>[i]"), so a virtual call stops with
 *     the class and slot;
 *   - _acmdln: a pointer to the command line "FF6.exe";
 *   - ?_BADOFF@std@@3_JB: the 64-bit -1 the C++ library defines;
 *   - glew32.dll's __glewX: GLEW's function-pointer variable for the GL entry point glX; it holds
 *     the guest address of the glX shim (src/hle/ff6_opengl32.c), so `call [__glewX]` lands there;
 *   - anything else: 64 zeroed bytes.
 * MSVC-decorated names say what they are: ??_7 = vftable, @@2 = static member, @@3 = global
 * variable; functions use other letters.
 */
#include <stdio.h>
#include <stdint.h>
#include <string.h>
#include <strings.h>
#include "guest_alloc.h"
#include "win32hle.h"
#include "ff6_boot.h"

#define VTABLE_SLOTS 16

static int is_data_import(const char *dll, const char *name) {
    if (!strncmp(name, "??_7", 4)) return 1;
    if (strstr(name, "@@2") || strstr(name, "@@3")) return 1;
    if (!strcasecmp(dll, "glew32.dll")) return !strncmp(name, "__glew", 6);
    if (!strcasecmp(dll, "MSVCR120.dll"))
        return !strcmp(name, "_fmode") || !strcmp(name, "_commode") || !strcmp(name, "_acmdln")
            || !strcmp(name, "_wcmdln") || !strcmp(name, "_environ") || !strcmp(name, "__initenv");
    return 0;
}

static uint32_t make_block(const char *dll, const char *name) {
    if (!strncmp(name, "??_7", 4)) {
        uint32_t *vt = guest_calloc(VTABLE_SLOTS, 4);
        for (int i = 0; i < VTABLE_SLOTS; i++) {
            char slot[256];
            snprintf(slot, sizeof slot, "%s!%s[%d]", dll, name, i);
            vt[i] = hle_resolve_or_stub(strdup(slot));  /* the registry keeps the pointer */
        }
        return (uint32_t)(uintptr_t)vt;
    }
    uint32_t *blk = guest_calloc(16, 4);
    if (!strcmp(name, "_acmdln")) {
        char *cmd = guest_calloc(1, 16);
        strcpy(cmd, "FF6.exe");
        blk[0] = (uint32_t)(uintptr_t)cmd;
    } else if (!strcmp(name, "?_BADOFF@std@@3_JB")) {
        blk[0] = blk[1] = 0xFFFFFFFFu;
    } else if (!strcasecmp(dll, "glew32.dll")) {
        char fn[128];
        snprintf(fn, sizeof fn, "gl%s", name + 6);          /* __glewActiveTexture -> glActiveTexture */
        blk[0] = hle_resolve_or_stub(strdup(fn));
    }
    return (uint32_t)(uintptr_t)blk;
}

/* Works for any mapped image (FF6.exe, or a second module such as msvcp120.dll). */
int ff6_bind_data_imports(uint32_t base, const char *exe_path) {
    /* The import directory's RVA, from the file's headers; the tables themselves are read from
     * the mapped image. */
    FILE *f = fopen(exe_path, "rb");
    if (!f) return 0;
    unsigned char hdr[4096];
    size_t got = fread(hdr, 1, sizeof hdr, f);
    fclose(f);
    if (got < 512) return 0;
    uint32_t pe = *(uint32_t *)(hdr + 0x3C);
    uint32_t imp_rva = *(uint32_t *)(hdr + pe + 24 + 96 + 8);
    int n = 0;
    for (const uint32_t *d = (const uint32_t *)(uintptr_t)(base + imp_rva); d[3]; d += 5) {
        const char *dll = (const char *)(uintptr_t)(base + d[3]);
        uint32_t *names = (uint32_t *)(uintptr_t)(base + (d[0] ? d[0] : d[4]));
        uint32_t *iat = (uint32_t *)(uintptr_t)(base + d[4]);
        for (int i = 0; names[i]; i++) {
            if (names[i] & 0x80000000u) continue;                      /* by ordinal */
            const char *name = (const char *)(uintptr_t)(base + names[i] + 2);
            if (!is_data_import(dll, name)) continue;
            iat[i] = make_block(dll, name);
            n++;
        }
    }
    return n;
}
