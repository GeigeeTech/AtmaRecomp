/*
 * ff6_mods.c - Atma Weapon's mods, applied the way the game would see them on Windows, without
 * touching the player's game folder.
 *
 * What Atma Weapon does on Windows (its MSI, docs/NOTES.md), and what stands for it here:
 *   1. FFVI_Explore "-moddingmode" unpacks main.obb so the game reads loose files. The game asks
 *      main.obb first and opens obb/<name> from disk only when main.obb has no entry for it
 *      (0x0043F960 -> 0x00440120). Here: a hook on that one lookup call (0x0043F9D3) answers
 *      "not in main.obb" when an enabled mod, or the game folder itself, has obb/<name>.
 *   2. Every mod .7z is extracted over the game root, in file-name order (later ones overwrite
 *      earlier ones). Here: the launcher extracts each into its own folder and lists the folders
 *      in the profile, highest priority first; at start every file in them is indexed, and the
 *      path layer (ff6_paths.c) opens a mod's copy in place of the game's.
 *   3. .ips patches to obb/misc/rom.bin (the embedded GBA ROM): the launcher builds the patched
 *      obb/misc/rom.bin.gz from the player's main.obb into an overlay folder (lowest priority,
 *      as on Windows where the mods are extracted after the ROM is recompressed).
 *   4. .dif/.ips patches to ff6.exe: applied here to the mapped image. Data bytes take effect as
 *      they are. Code bytes take effect through the lifted variants of known patches
 *      (tools/ff6_atma_manifest.py -> run_lift.py --manifests); a code change this build has no
 *      variant for is reported, never ignored silently.
 *
 * The profile (written by the launcher, android/.../ModsPrep.java), one item per line:
 *   overlay <absolute folder>      an enabled mod's files, highest priority first
 *   exe_patch <absolute file>      a .dif or .ips for ff6.exe, in the order to apply
 * FF6_MODS=0 turns all of it off; FF6_LOOSE_OBB=0 keeps loose obb/ files in the game folder from
 * overriding main.obb (mods still do).
 */
#define _GNU_SOURCE
#include <ctype.h>
#include <dirent.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/stat.h>
#include "recomp_types.h"
#include "win32hle.h"
#include "ff6_boot.h"
#include "ff6_hle.h"
#include "ff6_mods.h"

/* ---- the overlay index: lower-case game-relative path -> host path ------------------------ */
typedef struct { char *key, *path; } slot_t;
static slot_t *g_tab;
static uint32_t g_cap, g_used;
static int g_enabled, g_loose_obb = 1;
static char g_game_dir[1024];

static uint32_t hash_str(const char *s) {
    uint32_t h = 2166136261u;
    for (; *s; s++) h = (h ^ (uint8_t)tolower((unsigned char)*s)) * 16777619u;
    return h;
}
static void tab_put(char *key, char *path);
static void tab_grow(void) {
    slot_t *old = g_tab;
    uint32_t oc = g_cap;
    g_cap = g_cap ? g_cap * 2 : 4096;
    g_tab = calloc(g_cap, sizeof *g_tab);
    g_used = 0;
    for (uint32_t i = 0; i < oc; i++) if (old[i].key) tab_put(old[i].key, old[i].path);
    free(old);
}
static void tab_put(char *key, char *path) {                  /* replaces: later = higher priority */
    if ((g_used + 1) * 2 > g_cap) tab_grow();
    for (uint32_t i = hash_str(key) & (g_cap - 1);; i = (i + 1) & (g_cap - 1)) {
        if (!g_tab[i].key) { g_tab[i].key = key; g_tab[i].path = path; g_used++; return; }
        if (!strcmp(g_tab[i].key, key)) { free(g_tab[i].key); free(g_tab[i].path); g_tab[i].key = key; g_tab[i].path = path; return; }
    }
}
static const char *tab_get(const char *key) {
    if (!g_cap) return NULL;
    for (uint32_t i = hash_str(key) & (g_cap - 1); g_tab[i].key; i = (i + 1) & (g_cap - 1))
        if (!strcmp(g_tab[i].key, key)) return g_tab[i].path;
    return NULL;
}

static int index_dir(const char *root, const char *rel, int *binaries) {
    char dir[1400];
    snprintf(dir, sizeof dir, "%s%s%s", root, *rel ? "/" : "", rel);
    DIR *d = opendir(dir);
    if (!d) return 0;
    int n = 0;
    struct dirent *e;
    while ((e = readdir(d))) {
        if (!strcmp(e->d_name, ".") || !strcmp(e->d_name, "..")) continue;
        if (!strncmp(e->d_name, ".ff6recomp", 10)) continue;     /* the launcher's extraction marker */
        char sub[1024], full[1600];
        snprintf(sub, sizeof sub, "%s%s%s", rel, *rel ? "/" : "", e->d_name);
        snprintf(full, sizeof full, "%s/%s", root, sub);
        struct stat st;
        if (stat(full, &st) != 0) continue;
        if (S_ISDIR(st.st_mode)) { n += index_dir(root, sub, binaries); continue; }
        size_t l = strlen(sub);
        if (l > 4 && (!strcasecmp(sub + l - 4, ".exe") || !strcasecmp(sub + l - 4, ".dll"))) {
            (*binaries)++;                    /* the game is built from the player's own FF6.exe */
            continue;
        }
        char *key = strdup(sub);
        for (char *c = key; *c; c++) *c = (char)tolower((unsigned char)*c);
        tab_put(key, strdup(full));
        n++;
    }
    closedir(d);
    return n;
}

/* ---- exe patches ----------------------------------------------------------------------------- */
#define MAX_PATCHES 32
static char *g_exe_patches[MAX_PATCHES];
static int g_n_exe_patches;

typedef struct { uint32_t start, end; const char *bytes, *mask; } ff6_code_variant_t;
extern const ff6_code_variant_t ff6_code_variants[];
extern const uint32_t ff6_code_variant_count;
int ff6_code_match(uint32_t va, const char *bytes, const char *mask, uint32_t n);

void ff6_mods_init(const char *game_dir, const char *profile) {
    snprintf(g_game_dir, sizeof g_game_dir, "%s", game_dir);
    const char *e = getenv("FF6_MODS");
    if (e && !strcmp(e, "0")) { ff6_log("mods: off (FF6_MODS=0)"); return; }
    e = getenv("FF6_LOOSE_OBB");
    if (e && !strcmp(e, "0")) g_loose_obb = 0;
    g_enabled = 1;
    if (!profile || !*profile) { ff6_log("mods: none enabled"); return; }
    FILE *f = fopen(profile, "r");
    if (!f) { ff6_log("mods: no profile at %s: none enabled", profile); return; }
    char *overlays[256];
    int no = 0;
    char line[1200];
    while (fgets(line, sizeof line, f)) {
        line[strcspn(line, "\r\n")] = 0;
        if (!strncmp(line, "overlay ", 8) && no < 256) overlays[no++] = strdup(line + 8);
        else if (!strncmp(line, "exe_patch ", 10) && g_n_exe_patches < MAX_PATCHES)
            g_exe_patches[g_n_exe_patches++] = strdup(line + 10);
    }
    fclose(f);
    /* lowest priority first, so a higher one replaces its entries */
    for (int i = no - 1; i >= 0; i--) {
        int bins = 0;
        int n = index_dir(overlays[i], "", &bins);
        const char *name = strrchr(overlays[i], '/');
        ff6_log("mod %d: %s: %d files%s", no - i, name ? name + 1 : overlays[i], n,
                bins ? " (its .exe/.dll files are not used: the game is built from your FF6.exe)" : "");
        free(overlays[i]);
    }
    ff6_log("mods: %d enabled, %u files indexed, %d exe patches", no, g_used, g_n_exe_patches);
}

const char *ff6_mods_lookup(const char *rel) {
    if (!g_enabled || !g_used || !rel) return NULL;
    while (rel[0] == '.' && rel[1] == '/') rel += 2;
    char key[1024];
    size_t k = 0;
    for (; *rel && k + 1 < sizeof key; rel++) {
        char c = *rel == '\\' ? '/' : *rel;
        if (c == '/' && k && key[k - 1] == '/') continue;
        key[k++] = (char)tolower((unsigned char)c);
    }
    key[k] = 0;
    return tab_get(key);
}

/* File offset -> VA, from the section table of the image mapped at base. */
static uint32_t off_to_va(uint32_t base, uint32_t off, int *code) {
    const uint8_t *h = (const uint8_t *)GPTR(base);
    uint32_t pe = *(const uint32_t *)(h + 0x3C);
    uint16_t nsec = *(const uint16_t *)(h + pe + 6), osz = *(const uint16_t *)(h + pe + 20);
    const uint8_t *s = h + pe + 24 + osz;
    for (int i = 0; i < nsec; i++, s += 40) {
        uint32_t va = *(const uint32_t *)(s + 12), rs = *(const uint32_t *)(s + 16), ro = *(const uint32_t *)(s + 20);
        if (off >= ro && off < ro + rs) {
            *code = (*(const uint32_t *)(s + 36) & 0x20000000u) != 0;
            return base + va + off - ro;
        }
    }
    return 0;
}

#define MAX_CODE_BYTES 4096
static uint32_t g_code_va[MAX_CODE_BYTES];
static int g_n_code;

/* One byte of a patch: OLD is checked when the format carries it (.dif). */
static int patch_byte(uint32_t base, uint32_t off, int old, uint8_t val, int *ndata, int *ncode) {
    int code = 0;
    uint32_t va = off_to_va(base, off, &code);
    if (!va) return -1;
    uint8_t *p = (uint8_t *)GPTR(va);
    if (old >= 0 && *p != (uint8_t)old && *p != val) return -2;
    *p = val;
    if (code) { (*ncode)++; if (g_n_code < MAX_CODE_BYTES) g_code_va[g_n_code++] = va; }
    else (*ndata)++;
    return 0;
}

static int apply_dif(uint32_t base, const char *path, int *ndata, int *ncode) {
    FILE *f = fopen(path, "r");
    if (!f) return -1;
    char line[256];
    int bad = 0;
    while (fgets(line, sizeof line, f)) {
        unsigned off, a, b;
        if (sscanf(line, "%x: %x %x", &off, &a, &b) == 3)
            if (patch_byte(base, off, (int)a, (uint8_t)b, ndata, ncode) != 0) bad++;
    }
    fclose(f);
    return bad;
}

static int apply_ips(uint32_t base, const char *path, int *ndata, int *ncode) {
    FILE *f = fopen(path, "rb");
    if (!f) return -1;
    uint8_t hdr[5];
    if (fread(hdr, 1, 5, f) != 5 || memcmp(hdr, "PATCH", 5)) { fclose(f); return -1; }
    int bad = 0;
    for (;;) {
        uint8_t r[5];
        if (fread(r, 1, 3, f) != 3 || !memcmp(r, "EOF", 3)) break;
        if (fread(r + 3, 1, 2, f) != 2) break;
        uint32_t off = (uint32_t)r[0] << 16 | (uint32_t)r[1] << 8 | r[2], n = (uint32_t)r[3] << 8 | r[4];
        if (n == 0) {
            uint8_t rle[3];
            if (fread(rle, 1, 3, f) != 3) break;
            for (uint32_t k = 0, c = (uint32_t)rle[0] << 8 | rle[1]; k < c; k++)
                if (patch_byte(base, off + k, -1, rle[2], ndata, ncode) != 0) bad++;
        } else {
            for (uint32_t k = 0; k < n; k++) {
                int c = fgetc(f);
                if (c == EOF) break;
                if (patch_byte(base, off + k, -1, (uint8_t)c, ndata, ncode) != 0) bad++;
            }
        }
    }
    fclose(f);
    return bad;
}

int ff6_mods_patch_exe(uint32_t base) {
    if (!g_enabled) return 0;
    int applied = 0;
    for (int i = 0; i < g_n_exe_patches; i++) {
        const char *p = g_exe_patches[i];
        const char *name = strrchr(p, '/') ? strrchr(p, '/') + 1 : p;
        size_t l = strlen(p);
        int nd = 0, nc = 0, first = g_n_code;
        int bad = l > 4 && !strcasecmp(p + l - 4, ".dif") ? apply_dif(base, p, &nd, &nc) : apply_ips(base, p, &nd, &nc);
        if (bad < 0) { ff6_log("exe patch %s: cannot read it", name); continue; }
        /* every code byte must sit in a lifted variant that now matches memory */
        int uncovered = 0;
        uint32_t first_unc = 0;
        for (int k = first; k < g_n_code; k++) {
            uint32_t va = g_code_va[k];
            int ok = 0;
            for (uint32_t v = 0; v < ff6_code_variant_count && !ok; v++) {
                const ff6_code_variant_t *cv = &ff6_code_variants[v];
                if (cv->bytes && va >= cv->start && va < cv->end &&
                    ff6_code_match(cv->start, cv->bytes, cv->mask, cv->end - cv->start)) ok = 1;
            }
            if (!ok) { if (!uncovered) first_unc = va; uncovered++; }
        }
        ff6_log("exe patch %s: %d data bytes, %d code bytes%s%s", name, nd, nc,
                bad ? " -- SOME BYTES DID NOT MATCH THIS FF6.exe" : "",
                uncovered ? "" : (nc ? ", all in lifted variants" : ""));
        if (uncovered)
            ff6_log("exe patch %s: %d code bytes (first at 0x%08X) have no lifted variant in this build: "
                    "that part has no effect (re-lift with tools/ff6_atma_manifest.py manifests)",
                    name, uncovered, first_unc);
        applied++;
    }
    return applied;
}

/* ---- main.obb vs loose files ---------------------------------------------------------------- */
/* At 0x0043F9D3 FileOpen (0x0043F960, thiscall) asks bool 0x00440120(name): "is it in main.obb".
 * The guest stack holds [return][name]; ecx is the file object. */
#define OBB_LOOKUP_SITE 0x0043F9D3u
#define OBB_LOOKUP_FUNC 0x00440120u

/* The title screen's progress, for FF6_AUTOLOAD: bit 0 its logo is up (it waits for a button),
 * bit 1 its menu's layout has been opened (after that first button). */
static volatile int g_title_menu;
int ff6_title_menu_seen(void) { return g_title_menu; }

static void obb_lookup_hook(void) {
    static int log_all = -1;
    if (log_all < 0) { const char *e = getenv("FF6_LOG_OBB"); log_all = e && !strcmp(e, "1"); }
    const char *name = (const char *)GPTR(A32(0));
    if (strstr(name, "TitleLogo/Demo_TitleLogo.flb")) g_title_menu |= 1;
    if (strstr(name, "Ui/Title/Title.flb")) g_title_menu |= 2;
    char rel[700], host[1200];
    snprintf(rel, sizeof rel, "obb/%s", name);
    const char *mod = ff6_mods_lookup(rel);
    int loose = mod != NULL;
    if (!loose && g_enabled && g_loose_obb) {
        struct stat st;
        loose = stat(hle_host_path(rel, host, sizeof host), &st) == 0 && S_ISREG(st.st_mode);
    }
    if (loose) {                                         /* al = 0: not in main.obb */
        ff6_log("mods: %s from %s", rel, mod ? mod : "the game folder (loose file)");
        RET(0, 1);
        return;
    }
    if (log_all) ff6_log("obb: %s", name);
    recomp_func_t f = recomp_lookup(OBB_LOOKUP_FUNC);
    f();                                                 /* the original pops its argument */
}

void ff6_mods_install_hooks(void) {
    if (!g_enabled && !getenv("FF6_LOG_OBB") && !getenv("FF6_AUTOLOAD")) return;
    ff6_callsite_install(OBB_LOOKUP_SITE, obb_lookup_hook);
}
