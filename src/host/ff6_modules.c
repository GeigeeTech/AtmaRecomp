/*
 * ff6_modules.c - second lifted modules: DLLs from the game folder that are translated like
 * FF6.exe (run_lift.py --prefix) instead of reimplemented. The first is msvcp120.dll, the VS2013
 * C++ library: FF6.exe's inline iostream code reads its objects' fields directly, so only the
 * library's own code gets those layouts right.
 *
 * The second is ftgl.dll (FTGL + FreeType, the game's text renderer). It also asks for
 * 0x10000000, so it is lifted from a copy rebased to 0x10100000 (tools/ff6_rebase.py) and mapped
 * there with its relocations applied.
 *
 * Some devices already use those addresses (ART's Java heap starts as low as 0x02000000), so each
 * DLL also has a second lift for the gap right after FF6.exe (tools/prepare_device_kit.py,
 * DLL_FALLBACKS). Lifted code holds absolute addresses, so only addresses with a lift can be used.
 *
 * Loading one: reserve an available address with a matching lift, bind
 * its imports to the shims (unknown ones to self-naming stubs), give its data imports memory,
 * register its dispatch table (pcrecomp patch 0025), point FF6.exe's imports of it at its real
 * exports -- functions and data (vtables, locale::id objects) alike -- except the names FF6
 * reimplements on purpose (`keep`), then run its DllMain(DLL_PROCESS_ATTACH).
 */
#define _GNU_SOURCE
#include <errno.h>
#include <string.h>
#include <strings.h>
#include <sys/mman.h>
#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif
#include <stdio.h>
#include <stdlib.h>
#include "pe_format.h"
#include "pe_loader.h"
#include "win32hle.h"
#include "ff6_boot.h"
#include "ff6_hle.h"

static int in_table(const win32hle_shim *keep, const char *name) {
    for (; keep && keep->name; keep++) if (!strcmp(keep->name, name)) return 1;
    return 0;
}

/* RVA of an export by name in a mapped image, or 0. */
static uint32_t export_rva(uint32_t base, const char *name) {
    const unsigned char *h = GPTR(base);
    uint32_t pe = *(const uint32_t *)(h + 0x3C);
    uint32_t exp = *(const uint32_t *)(h + pe + 24 + 96);
    if (!exp) return 0;
    const uint32_t *ed = GPTR(base + exp);
    uint32_t nnames = ed[6];
    const uint32_t *funcs = GPTR(base + ed[7]), *names = GPTR(base + ed[8]);
    const uint16_t *ords = GPTR(base + ed[9]);
    uint32_t lo = 0, hi = nnames;                       /* export names are sorted */
    while (lo < hi) {
        uint32_t mid = (lo + hi) / 2;
        int c = strcmp((const char *)GPTR(base + names[mid]), name);
        if (!c) return funcs[ords[mid]];
        if (c < 0) lo = mid + 1; else hi = mid;
    }
    return 0;
}

/* recomp_pe_map, but at `base` instead of the header's ImageBase: sections copied to their VAs,
 * the rest zero (.bss), base relocations applied for the difference. The lift of a rebased
 * module was made from a copy relocated the same way (tools/ff6_rebase.py). */
static int map_at(const char *path, uint32_t base, uint32_t reserved_span, pe_image *img) {
    FILE *f = fopen(path, "rb");
    if (!f) { ff6_log("%s: cannot open it", path); return -1; }
    fseek(f, 0, SEEK_END);
    long flen = ftell(f);
    fseek(f, 0, SEEK_SET);
    uint8_t *file = malloc((size_t)flen);
    if (!file || fread(file, 1, (size_t)flen, f) != (size_t)flen) { fclose(f); free(file); return -1; }
    fclose(f);
    pe_dos_header *dos = (pe_dos_header *)file;
    pe_nt_headers32 *nt = (pe_nt_headers32 *)(file + dos->e_lfanew);
    if (dos->e_magic != 0x5A4D || nt->Signature != 0x00004550 || nt->OptionalHeader.Magic != 0x10B) {
        free(file); ff6_log("%s: not a PE32 image", path); return -1;
    }
    pe_opt_header32 *opt = &nt->OptionalHeader;
    uint32_t span = (opt->SizeOfImage + 0xFFFu) & ~0xFFFu;
    if (!span || span > reserved_span) { free(file); return -1; }
    void *p = GPTR(base);
    memcpy(p, file, opt->SizeOfHeaders);
    pe_section_header *sec = (pe_section_header *)((uint8_t *)opt + nt->FileHeader.SizeOfOptionalHeader);
    for (int i = 0; i < nt->FileHeader.NumberOfSections; i++) {
        uint32_t copy = sec[i].SizeOfRawData < sec[i].VirtualSize ? sec[i].SizeOfRawData : sec[i].VirtualSize;
        if (copy && (size_t)sec[i].PointerToRawData + copy <= (size_t)flen)
            memcpy((uint8_t *)p + sec[i].VirtualAddress, file + sec[i].PointerToRawData, copy);
    }
    if (base != opt->ImageBase) {
        pe_data_dir r = opt->DataDirectory[PE_DIR_BASERELOC];
        recomp_pe_relocate(base, r.VirtualAddress, r.Size, (int32_t)(base - opt->ImageBase));
        /* the mapped header says where it now is (GetModuleHandle-style readers, our export_rva) */
        ((pe_nt_headers32 *)((uint8_t *)p + dos->e_lfanew))->OptionalHeader.ImageBase = base;
    }
    img->base = base;
    img->image_base = opt->ImageBase;
    img->span = span;
    img->entry = base + opt->AddressOfEntryPoint;
    img->import_rva = opt->DataDirectory[PE_DIR_IMPORT].VirtualAddress;
    free(file);
    return 0;
}

/* The IAT slot through which the image at exe_base imports `name` from `dll`, or NULL. */
uint32_t *ff6_iat_slot(uint32_t exe_base, const char *dll, const char *name) {
    const unsigned char *h = GPTR(exe_base);
    uint32_t pe = *(const uint32_t *)(h + 0x3C);
    uint32_t imp = *(const uint32_t *)(h + pe + 24 + 96 + 8);
    for (const uint32_t *d = GPTR(exe_base + imp); d[3]; d += 5) {
        if (strcasecmp((const char *)GPTR(exe_base + d[3]), dll)) continue;
        const uint32_t *names = GPTR(exe_base + (d[0] ? d[0] : d[4]));
        uint32_t *iat = GPTR(exe_base + d[4]);
        for (int i = 0; names[i]; i++)
            if (!(names[i] & 0x80000000u) && !strcmp((const char *)GPTR(exe_base + names[i] + 2), name)) return &iat[i];
    }
    return NULL;
}

/* Log what already holds part of [lo, hi): the /proc/self/maps lines, e.g.
 * "[anon:dalvik-main space (region space)]" for ART's Java heap. A bug report then names the
 * owner, and the next fallback address can be picked from real device layouts. */
void ff6_log_owners(const char *file, uint32_t lo, uint32_t hi) {
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return;
    char line[512];
    int shown = 0, more = 0;
    while (fgets(line, sizeof line, f)) {
        line[strcspn(line, "\n")] = 0;
        unsigned long long a, b;
        char perms[8] = "";
        int name = 0;
        if (sscanf(line, "%llx-%llx %7s %*s %*s %*s %n", &a, &b, perms, &name) < 2) continue;
        if (b <= (uintptr_t)GPTR(lo) || a >= (uintptr_t)GPTR(hi)) continue;
        if (shown == 4) { more++; continue; }
        shown++;
        ff6_log("%s:   0x%08llX-0x%08llX %s %s", file, a, b, perms,
                name > 0 && line[name] ? line + name : "(anonymous)");
    }
    fclose(f);
    if (more) ff6_log("%s:   and %d more mappings", file, more);
}

/* The loaded modules' guest ranges, for code that checks whether a guest pointer is readable. */
static struct { uint32_t lo, hi; } g_modules[4];
static int g_module_count;

int ff6_module_range(int i, uint32_t *lo, uint32_t *hi) {
    if (i < 0 || i >= g_module_count) return 0;
    *lo = g_modules[i].lo;
    *hi = g_modules[i].hi;
    return 1;
}

const ff6_module_layout *ff6_reserve_module(const char *file, uint32_t span,
                                          const ff6_module_layout *layouts, size_t count) {
    for (size_t i = 0; i < count; i++) {
        uint32_t base = layouts[i].base;
        void *p = mmap(GPTR(base), span, PROT_READ | PROT_WRITE,
                       MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
        if (p == GPTR(base)) {
            if (i) ff6_log("%s: using fallback address 0x%08X", file, base);
            return &layouts[i];
        }
        int err = errno;
        ff6_log("%s: cannot reserve 0x%08X-0x%08X (%s)", file, base, base + span,
                p == MAP_FAILED ? strerror(err) : "moved");
        if (p != MAP_FAILED) munmap(p, span);
        else if (err == EEXIST) ff6_log_owners(file, base, base + span);
    }
    ff6_log("%s: no free address with a matching game build", file);
    return NULL;
}

int ff6_load_module(const char *file, const ff6_module_layout *layout, uint32_t span,
                    uint32_t exe_base, const win32hle_shim *keep) {
    pe_image img;
    if (map_at(file, layout->base, span, &img) != 0) {
        ff6_log("%s: could not map it at 0x%08X", file, layout->base);
        return -1;
    }
    if (g_module_count < (int)(sizeof g_modules / sizeof *g_modules)) {
        g_modules[g_module_count].lo = layout->base;
        g_modules[g_module_count++].hi = layout->base + span;
    }
    int unresolved = recomp_pe_bind(&img, hle_resolve_or_stub);
    int data = ff6_bind_data_imports(img.base, file);
    hle_add_dispatch_table(layout->table, layout->count);

    /* FF6.exe's imports from this DLL -> its exports */
    const unsigned char *h = GPTR(exe_base);
    uint32_t pe = *(const uint32_t *)(h + 0x3C);
    uint32_t imp = *(const uint32_t *)(h + pe + 24 + 96 + 8);
    int linked = 0, kept = 0, missing = 0;
    for (const uint32_t *d = GPTR(exe_base + imp); d[3]; d += 5) {
        if (strcasecmp((const char *)GPTR(exe_base + d[3]), file)) continue;
        const uint32_t *names = GPTR(exe_base + (d[0] ? d[0] : d[4]));
        uint32_t *iat = GPTR(exe_base + d[4]);
        for (int i = 0; names[i]; i++) {
            if (names[i] & 0x80000000u) continue;
            const char *name = GPTR(exe_base + names[i] + 2);
            if (in_table(keep, name)) { kept++; continue; }
            uint32_t rva = export_rva(img.base, name);
            if (!rva) { missing++; ff6_log("%s has no export %s", file, name); continue; }
            iat[i] = img.base + rva;
            linked++;
        }
    }
    ff6_log("%s: mapped at 0x%08X, %d of its imports unresolved (stubs), %d data imports, "
            "%d FF6.exe imports linked to it, %d kept as FF6 shims, %d missing",
            file, img.base, unresolved, data, linked, kept, missing);

    uint32_t args[3] = { img.base, 1u /* DLL_PROCESS_ATTACH */, 0 };
    uint32_t ok = hle_call_guest(img.entry, 3, args);
    ff6_log("%s: DllMain(DLL_PROCESS_ATTACH) returned %u", file, ok);
    return ok ? 0 : -1;
}
