/*
 * ff6_debug.c - developer probes, each off unless its FF6_* switch is set (on the device:
 * files/env.txt, read by GameActivity).
 *
 * FF6_FTGL_DEBUG=1: FF6.exe's calls to FTTextureFont::FTTextureFont(const char *path) go through a
 * spy that runs the real constructor (lifted ftgl.dll), then reports the FreeType face FTGL made:
 * family, glyph count, character maps and the one selected. Text drawn as empty boxes (each
 * font's .notdef glyph) means no character maps to a glyph; this tells whether FreeType found
 * the font's cmap at all. Layout (FTGL 2.1.3, 32-bit): FTFont {vtable, FTFontImpl *impl};
 * FTFontImpl {vtable, FTFace face {vtable, FT_Face *ftFace, ...}}; FT_FaceRec: num_glyphs +16,
 * family_name +20, num_charmaps +36, charmaps +40, charmap +92; FT_CharMapRec: encoding +4,
 * platform_id +8 (u16), encoding_id +10 (u16).
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include "recomp_types.h"
#include "ff6_hle.h"
#include "ff6_boot.h"
#include "guest_alloc.h"

static uint32_t g_real_ftfont_ctor;

/* Readable guest memory only: FF6.exe's image, the lifted DLLs, the guest heap arena (all of it
 * is mapped, MAP_NORESERVE). Anything else (a stray value taken for a pointer) is not touched. */
static int gok(uint32_t p) {
    static uint32_t lo, hi;
    if (!hi) guest_alloc_arena(&lo, &hi);
    return (p >= 0x00400000u && p < 0x01E14000u - 64) || (p >= 0x10000000u && p < 0x1017E000u - 64)
        || (p >= lo && p < hi - 64);
}

static void spy_FTTextureFont(void) {                         /* __thiscall(const char *path) */
    uint32_t self = g_ecx, path = A32(0);
    hle_call_guest(g_real_ftfont_ctor, 1, &path);             /* ecx is still self */
    /* find the FT_FaceRec: a pointer (or pointer to pointer) near the FTGL objects whose
     * family_name (+20) is a printable string */
    uint32_t face = 0, where = 0;
    uint32_t roots[2] = { self, gok(self) ? MEM32(self + 4) : 0 };
    for (int r = 0; r < 2 && !face; r++) {
        if (!gok(roots[r])) continue;
        for (uint32_t k = 0; k < 64 && !face; k += 4) {
            uint32_t d = MEM32(roots[r] + k);
            uint32_t cand[2] = { d, gok(d) ? MEM32(d) : 0 };
            for (int c = 0; c < 2 && !face; c++) {
                if (!gok(cand[c]) || cand[c] >= 0x10000000u && cand[c] < 0x10200000u) continue;   /* not code/vtables */
                uint32_t fam = MEM32(cand[c] + 20);
                if (!gok(fam)) continue;
                const unsigned char *t = GPTR(fam);
                int n = 0;
                while (n < 40 && t[n] >= 0x20 && t[n] < 0x7F) n++;
                if (n >= 3 && t[n] == 0) { face = cand[c]; where = (uint32_t)(r << 16 | k << 4 | c); }
            }
        }
    }
    if (!face) {
        ff6_log("ftgl: font %s: no FreeType face found near 0x%08X", (const char *)GPTR(path), self);
        for (int r = 0; r < 2; r++) if (gok(roots[r])) {
            char line[200]; int o = 0;
            for (int k = 0; k < 12; k++) o += snprintf(line + o, sizeof line - o, " %08X", MEM32(roots[r] + 4 * k));
            ff6_log("ftgl:   %s 0x%08X:%s", r ? "impl" : "font", roots[r], line);
        }
    } else {
        ff6_log("ftgl:   face found at %s+0x%X%s", (where >> 16) ? "impl" : "font", (where >> 4) & 0xFFF, (where & 1) ? " (via a pointer)" : "");
        uint32_t fam = MEM32(face + 20), ncm = MEM32(face + 36), cms = MEM32(face + 40), cm = MEM32(face + 92);
        ff6_log("ftgl: font %s: family \"%s\", %u glyphs, %u charmaps, selected 0x%08X (encoding %08X)",
                (const char *)GPTR(path), gok(fam) ? (const char *)GPTR(fam) : "?", MEM32(face + 16), ncm, cm,
                gok(cm) ? MEM32(cm + 4) : 0);
        /* TT_FaceRec keeps the loaded 'cmap' table as {FT_Byte *cmap_table; FT_ULong cmap_size}:
         * find a (pointer, size) pair whose data starts like a cmap header (version 0) */
        int found = 0;
        for (uint32_t k = 100; k < 0x600 && !found; k += 4) {
            uint32_t t = MEM32(face + k), n = MEM32(face + k + 4);
            if (!gok(t) || n < 12 || n > (8u << 20)) continue;
            const uint8_t *c = GPTR(t);
            unsigned ver = c[0] << 8 | c[1], nt = c[2] << 8 | c[3];
            if (ver != 0 || nt == 0 || nt > 32 || 4u + 8u * nt > n) continue;
            found = 1;
            ff6_log("ftgl:   cmap table at face+0x%X: %u bytes, %u subtables", k, n, nt);
            for (unsigned i = 0; i < nt; i++) {
                const uint8_t *e = c + 4 + 8 * i;
                uint32_t off = (uint32_t)e[4] << 24 | e[5] << 16 | e[6] << 8 | e[7];
                unsigned fmt = off + 2 <= n ? (unsigned)(c[off] << 8 | c[off + 1]) : 0xFFFF;
                ff6_log("ftgl:     subtable %u: platform %u encoding %u offset %u format %u", i,
                        e[0] << 8 | e[1], e[2] << 8 | e[3], off, fmt);
            }
        }
        if (!found) ff6_log("ftgl:   no loaded cmap table found in the face");
        for (uint32_t i = 0; i < ncm && i < 8 && gok(cms); i++) {
            uint32_t c = MEM32(cms + 4 * i);
            if (gok(c)) ff6_log("ftgl:   charmap %u: encoding %08X platform %u encoding id %u", i, MEM32(c + 4),
                                (unsigned)MEM16(c + 8), (unsigned)MEM16(c + 10));
        }
    }
    g_ecx = self;
    RET(self, 1);
}

/* FF6_MEMFIND=<file>: every 60 frames, if <file> exists, each line in it is a byte pattern in hex
 * ("04 27 00 4D 00", "??" matches any byte; '#' starts a comment), or "dump <addr> <len>" (hex)
 * to write that memory to <file>.<addr>.bin. Guest memory is searched
 * for each one: FF6.exe's image, the lifted DLLs, and the resident pages of the guest heap
 * (mincore, so unmapped holes and never-touched pages are skipped). Hits are logged with the
 * 32 bytes that follow, then <file> is renamed <file>.done. Runs on the game thread between
 * frames, under the machine lock, so the game's memory is not changing while it is read. */
static int parse_pattern(const char *s, int *pat, int max) {
    int n = 0;
    while (*s && *s != '#' && n < max) {
        if (*s == ' ' || *s == '\t' || *s == ',' || *s == '\r' || *s == '\n') { s++; continue; }
        if (s[0] == '?' && s[1] == '?') { pat[n++] = -1; s += 2; continue; }
        char h[3] = { s[0], s[1], 0 }, *end;
        long v = strtol(h, &end, 16);
        if (end != h + 2) return 0;
        pat[n++] = (int)v;
        s += 2;
    }
    return n;
}

static void scan_range(uint32_t lo, uint32_t hi, const int *pat, int n, int *hits) {
    const uint32_t page = 4096;
    unsigned char vec[256];
    for (uint32_t base = lo; base < hi && *hits < 32; base += 256 * page) {
        uint32_t len = hi - base < 256 * page ? hi - base : 256 * page;
        uint32_t pages = (len + page - 1) / page;
        if (mincore((void *)(uintptr_t)base, len, vec) != 0) {
            for (uint32_t i = 0; i < pages; i++)          /* a hole in this chunk: page by page */
                vec[i] = mincore((void *)(uintptr_t)(base + i * page), page, vec + i) == 0 && (vec[i] & 1);
        }
        for (uint32_t i = 0; i < pages && *hits < 32; i++) {
            if (!(vec[i] & 1)) continue;
            /* readable bytes from this page on: this page, plus the next one when it is resident
             * (a match or the logged context may run into it, never into an unmapped page) */
            uint32_t pa = base + i * page;
            uint32_t avail = page + ((i + 1 < pages && (vec[i + 1] & 1)) ? page : 0);
            if (pa + avail > hi) avail = hi - pa;
            const uint8_t *p = (const uint8_t *)(uintptr_t)pa;
            for (uint32_t k = 0; k < page && k + (uint32_t)n <= avail && *hits < 32; k++) {
                int j = 0;
                while (j < n && (pat[j] < 0 || p[k + j] == pat[j])) j++;
                if (j < n) continue;
                char line[160]; int o = 0;
                for (uint32_t b = 0; b < 32 && k + b < avail; b++) o += snprintf(line + o, sizeof line - o, " %02X", p[k + b]);
                ff6_log("memfind:   0x%08X:%s", pa + k, line);
                (*hits)++;
            }
        }
    }
}

void ff6_debug_frame(void) {
    static const char *req;
    static int init;
    static unsigned frame;
    if (!init) {
        init = 1;
        req = getenv("FF6_MEMFIND");
        if (req && !*req) req = NULL;
        if (req) ff6_log("debug: memory search requests are read from %s", req);
    }
    if (!req || ++frame % 60) return;
    FILE *f = fopen(req, "r");
    if (!f) return;
    uint32_t alo, ahi;
    guest_alloc_arena(&alo, &ahi);
    char line[1024];
    while (fgets(line, sizeof line, f)) {
        unsigned addr, len;
        if (sscanf(line, "dump %x %x", &addr, &len) == 2) {
            /* "dump <hex addr> <hex length>": raw bytes to <file>.<addr>.bin, if all resident */
            unsigned char vec[1024];
            uint32_t lo = addr & ~4095u, pages = (addr + len - lo + 4095) / 4096;
            int ok = len > 0 && len <= (4u << 20) && pages <= sizeof vec &&
                     mincore((void *)(uintptr_t)lo, pages * 4096, vec) == 0;
            for (uint32_t i = 0; ok && i < pages; i++) ok = vec[i] & 1;
            char out[1100];
            snprintf(out, sizeof out, "%s.%08X.bin", req, addr);
            FILE *d = ok ? fopen(out, "wb") : NULL;
            if (d) { fwrite((const void *)(uintptr_t)addr, 1, len, d); fclose(d); }
            ff6_log("memfind: dump 0x%08X+0x%X -> %s", addr, len, d ? out : "not resident (skipped)");
            continue;
        }
        int pat[256], n = parse_pattern(line, pat, 256);
        if (n <= 0) continue;
        int hits = 0;
        line[strcspn(line, "\r\n")] = 0;
        ff6_log("memfind: [%s]", line);
        scan_range(0x00400000u, 0x01E14000u, pat, n, &hits);
        scan_range(0x10000000u, 0x10200000u, pat, n, &hits);
        scan_range(alo, ahi, pat, n, &hits);
        ff6_log("memfind: %d hit%s%s", hits, hits == 1 ? "" : "s", hits >= 32 ? " (stopped at 32)" : "");
    }
    fclose(f);
    char done[1100];
    snprintf(done, sizeof done, "%s.done", req);
    rename(req, done);
}

void ff6_debug_install(uint32_t exe_base) {
    const char *e = getenv("FF6_FTGL_DEBUG");
    if (e && !strcmp(e, "1")) {
        uint32_t *slot = ff6_iat_slot(exe_base, "ftgl.dll", "??0FTTextureFont@@QAE@PBD@Z");
        if (slot) {
            g_real_ftfont_ctor = *slot;
            *slot = hle_resolve("ff6debug!FTTextureFont");
            ff6_log("debug: FTTextureFont constructor spied (real 0x%08X)", g_real_ftfont_ctor);
        }
    }
}

const win32hle_shim ff6_debug[] = {
    { "ff6debug!FTTextureFont", spy_FTTextureFont },
    { 0, 0 }
};
