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
/* p is inside a loaded DLL (msvcp120.dll, ftgl.dll: code and vtables), wherever it was mapped. */
static int in_dll(uint32_t p, uint32_t margin) {
    uint32_t lo, hi;
    for (int i = 0; ff6_module_range(i, &lo, &hi); i++)
        if (p >= lo && p < hi - margin) return 1;
    return 0;
}

static int gok(uint32_t p) {
    static uint32_t lo, hi;
    if (!hi) guest_alloc_arena(&lo, &hi);
    return (p >= 0x00400000u && p < 0x01E14000u - 64) || in_dll(p, 64) || (p >= lo && p < hi - 64);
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
                if (!gok(cand[c]) || in_dll(cand[c], 0)) continue;   /* not code/vtables */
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

/* FF6_BMTRACE=<marker file>: the battle menu's objects, traced. From the battle UI singleton
 * ([0x01CA3F90], made by 0x00577E30; its +0 is the cBattleCommand), every guest-heap object
 * within BT_DEPTH pointer hops (its first BT_SIZE bytes, at most BT_MAX objects) is compared with
 * the previous frame, and each changed dword is logged with the object's first dword (its vtable,
 * for C++ objects). A field that keeps changing is logged BT_NOISY times, then left out. The graph
 * is walked again every 30 frames, so windows the menu opens later are picked up. If the marker
 * file exists, its text is logged ("bm MARK ...") and the file removed: a driver script marks
 * each button press that way. Off unless set; costs nothing outside battles. */
#define BT_MAX 320
#define BT_SIZE 0x400
#define BT_DEPTH 5
#define BT_NOISY 24
static struct bt_obj {
    uint32_t addr, from, from_off;
    int depth;
    uint32_t prev[BT_SIZE / 4];
    uint8_t changes[BT_SIZE / 4];
} bt[BT_MAX], bt_next[BT_MAX];
static int bt_n;

static int bt_find(const struct bt_obj *list, int n, uint32_t addr) {
    for (int i = 0; i < n; i++) if (list[i].addr == addr) return i;
    return -1;
}

/* FF6_BMTRACE_VT=<hex vtable>,...: roots found on the guest stack instead (the field menus are
 * objects of blocking menu loops: on the stack, or on the heap with a pointer on the stack).
 * The stack above the current guest esp is scanned, 256 KB at most. */
static uint32_t bt_vts[16];
static int bt_nvt;

static int bt_is_vt(uint32_t w) {
    for (int i = 0; i < bt_nvt; i++) if (bt_vts[i] == w) return 1;
    return 0;
}

static int bt_stack_roots(uint32_t *roots, int max, uint32_t lo, uint32_t hi) {
    int n = 0;
    uint32_t sp = g_esp & ~3u;
    if (sp < lo || sp >= hi) return 0;
    uint32_t end = sp + 0x40000u < hi ? sp + 0x40000u : hi;
    for (uint32_t p = sp; p < end && n < max; p += 4) {
        uint32_t w = MEM32(p), at = 0;
        if (bt_is_vt(w)) at = p;
        else if (w >= lo && w < hi - BT_SIZE && !(w & 3) && bt_is_vt(MEM32(w))) at = w;
        int dup = 0;
        for (int i = 0; i < n; i++) dup |= roots[i] == at;
        if (at && !dup) roots[n++] = at;
    }
    return n;
}

static void bt_walk(uint32_t root, uint32_t lo, uint32_t hi) {
    int n = 0;
    uint32_t roots[16];
    int nroots = bt_nvt ? bt_stack_roots(roots, 16, lo, hi) : 0;
    if (!bt_nvt) roots[nroots++] = root;
    for (int r = 0; r < nroots; r++) {
        bt_next[n].addr = roots[r]; bt_next[n].from = 0; bt_next[n].from_off = 0; bt_next[n].depth = 0; n++;
    }
    for (int i = 0; i < n; i++) {
        if (bt_next[i].depth >= BT_DEPTH) continue;
        const uint32_t *w = GPTR(bt_next[i].addr);
        for (int k = 0; k < BT_SIZE / 4 && n < BT_MAX; k++) {
            uint32_t p = w[k];
            if (p < lo || p >= hi - BT_SIZE || (p & 3) || bt_find(bt_next, n, p) >= 0) continue;
            bt_next[n].addr = p; bt_next[n].from = bt_next[i].addr; bt_next[n].from_off = (uint32_t)k * 4;
            bt_next[n].depth = bt_next[i].depth + 1;
            n++;
        }
    }
    for (int i = 0; i < n; i++) {                      /* keep what is known about each object */
        int old = bt_find(bt, bt_n, bt_next[i].addr);
        if (old >= 0) {
            memcpy(bt_next[i].prev, bt[old].prev, sizeof bt[old].prev);
            memcpy(bt_next[i].changes, bt[old].changes, sizeof bt[old].changes);
        } else {
            memcpy(bt_next[i].prev, GPTR(bt_next[i].addr), BT_SIZE);
            memset(bt_next[i].changes, 0, sizeof bt_next[i].changes);
            ff6_log("bm new %08X vt=%08X d%d from %08X+%03X", bt_next[i].addr, bt_next[i].prev[0],
                    bt_next[i].depth, bt_next[i].from, bt_next[i].from_off);
        }
    }
    memcpy(bt, bt_next, sizeof bt[0] * (size_t)n);
    bt_n = n;
}

static void bt_frame(const char *marker, unsigned frame) {
    FILE *m = fopen(marker, "r");
    if (m) {
        char text[128] = "";
        if (fgets(text, sizeof text, m)) text[strcspn(text, "\r\n")] = 0;
        fclose(m);
        remove(marker);
        ff6_log("bm MARK %u %s", frame, text);
    }
    uint32_t root = bt_nvt ? 1 : MEM32(0x01CA3F90u);
    static uint32_t last_root;
    if (root != last_root) {
        ff6_log("bm root %08X -> %08X (frame %u)", last_root, root, frame);
        last_root = root;
        bt_n = 0;
    }
    uint32_t lo, hi;
    guest_alloc_arena(&lo, &hi);
    if (!bt_nvt && (!root || root < lo || root >= hi)) return;
    if (bt_n == 0 || frame % 30 == 0) bt_walk(root, lo, hi);
    for (int i = 0; i < bt_n; i++) {
        const uint32_t *w = GPTR(bt[i].addr);
        for (int k = 0; k < BT_SIZE / 4; k++) {
            if (w[k] == bt[i].prev[k]) continue;
            if (bt[i].changes[k] < BT_NOISY) {
                bt[i].changes[k]++;
                ff6_log("bm %u %08X vt=%08X +%03X: %08X -> %08X%s", frame, bt[i].addr, bt[i].prev[0] == w[0] ? w[0] : bt[i].prev[0],
                        k * 4, bt[i].prev[k], w[k], bt[i].changes[k] == BT_NOISY ? " (noisy: no more)" : "");
            }
            bt[i].prev[k] = w[k];
        }
    }
}

/* FF6_FUNCSAMPLE=<marker file>: when the marker appears ("<label> <milliseconds>"), a host
 * thread spins on g_cur_func (written at every lifted function's entry) for that long and logs
 * each function seen, in first-seen order with a count. Comparing a window around an action with
 * an idle one names the functions the action ran. */
#include <pthread.h>
#include <time.h>
#define FS_MAX 4096
static uint32_t fs_va[FS_MAX], fs_hits[FS_MAX];

static void *fs_thread(void *arg) {
    const char *marker = arg;
    for (;;) {
        struct timespec nap = {0, 20 * 1000 * 1000};
        nanosleep(&nap, NULL);
        FILE *m = fopen(marker, "r");
        if (!m) continue;
        char label[64] = "?";
        int ms = 1000;
        if (fscanf(m, "%63s %d", label, &ms) < 1) ms = 1000;
        fclose(m);
        remove(marker);
        int n = 0;
        uint32_t last = 0;
        struct timespec t0, t;
        clock_gettime(CLOCK_MONOTONIC, &t0);
        for (unsigned spin = 0;; spin++) {
            uint32_t va = *(volatile uint32_t *)&g_cur_func;
            if (va != last) {
                last = va;
                int i = 0;
                while (i < n && fs_va[i] != va) i++;
                if (i == n && n < FS_MAX) { fs_va[n] = va; fs_hits[n] = 0; n++; }
                if (i < n) fs_hits[i]++;
            }
            if ((spin & 1023) == 0) {
                clock_gettime(CLOCK_MONOTONIC, &t);
                if ((t.tv_sec - t0.tv_sec) * 1000 + (t.tv_nsec - t0.tv_nsec) / 1000000 >= ms) break;
            }
        }
        ff6_log("funcsample %s: %d functions in %d ms", label, n, ms);
        for (int i = 0; i < n; i += 8) {
            char line[256];
            int o = 0;
            for (int k = i; k < n && k < i + 8; k++) o += snprintf(line + o, sizeof line - o, " %08X:%u", fs_va[k], fs_hits[k]);
            ff6_log("funcsample %s%s", label, line);
        }
    }
    return NULL;
}

void ff6_debug_frame(void) {
    static const char *req, *bmtrace;
    static int init;
    static unsigned frame;
    if (!init) {
        const char *fs = getenv("FF6_FUNCSAMPLE");
        if (fs && *fs) {
            pthread_t t;
            if (pthread_create(&t, NULL, fs_thread, (void *)fs) == 0) {
                pthread_detach(t);
                ff6_log("debug: function sampler on, marker file %s", fs);
            }
        }
        bmtrace = getenv("FF6_BMTRACE");
        if (bmtrace && !*bmtrace) bmtrace = NULL;
        if (bmtrace) ff6_log("debug: battle menu trace on, marker file %s", bmtrace);
        const char *vts = getenv("FF6_BMTRACE_VT");
        for (char *e; vts && *vts && bt_nvt < 16; vts = *e ? e + 1 : e) {
            bt_vts[bt_nvt++] = (uint32_t)strtoul(vts, &e, 16);
            if (e == vts) break;
        }
        if (bt_nvt) ff6_log("debug: menu trace roots: %d vtables on the guest stack", bt_nvt);
        init = 1;
        req = getenv("FF6_MEMFIND");
        if (req && !*req) req = NULL;
        if (req) ff6_log("debug: memory search requests are read from %s", req);
    }
    ++frame;
    if (bmtrace) bt_frame(bmtrace, frame);
    if (!req || frame % 60) return;
    FILE *f = fopen(req, "r");
    if (!f) return;
    uint32_t alo, ahi, dlo, dhi;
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
        for (int m = 0; ff6_module_range(m, &dlo, &dhi); m++) scan_range(dlo, dhi, pat, n, &hits);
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
