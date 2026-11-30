/*
 * ff6_paths.c - Windows guest paths -> Android host paths (overrides win32hle's weak
 * hle_host_path; used by CreateFileA, fopen, GetFileAttributes* and the MSVCR120 file shims).
 *
 *   - '\' becomes '/', and a drive prefix ("C:") is dropped;
 *   - Windows file names are case-insensitive, Android's are not: when the path does not exist as
 *     written, each component is matched case-insensitively against the directory, so
 *     "OBB\Font\Arial-Bold.TTF" finds obb/font/Arial-Bold.ttf (the game's loose-file path, and
 *     Atma Weapon's mods, rely on this on Windows).
 * Relative paths stay relative to the game folder (the game process chdir()s there).
 *
 * Mods (src/host/ff6_mods.c): a path inside the game folder that an enabled mod provides opens
 * the mod's copy instead, which is how Atma Weapon's mods, extracted over the game root on
 * Windows, reach the game here without changing the player's files.
 */
#define _GNU_SOURCE
#include <dirent.h>
#include <stdio.h>
#include <string.h>
#include <strings.h>
#include <unistd.h>
#include <sys/stat.h>
#include "win32hle.h"
#include "ff6_mods.h"

static int exists(const char *p) { struct stat st; return stat(p, &st) == 0; }

/* Rewrite `path` in place, component by component, to the existing case where one exists. */
static void fix_case(char *path) {
    char out[1024];
    size_t o = 0;
    const char *p = path;
    if (*p == '/') { out[o++] = '/'; p++; }
    out[o] = 0;
    while (*p) {
        const char *slash = strchr(p, '/');
        size_t len = slash ? (size_t)(slash - p) : strlen(p);
        char comp[256];
        if (len >= sizeof comp) return;
        memcpy(comp, p, len); comp[len] = 0;
        char probe[1024];
        snprintf(probe, sizeof probe, "%s%s", o ? out : "", comp);
        if (!exists(probe)) {
            DIR *d = opendir(o ? out : ".");
            if (d) {
                struct dirent *e;
                while ((e = readdir(d)))
                    if (!strcasecmp(e->d_name, comp)) { snprintf(comp, sizeof comp, "%s", e->d_name); break; }
                closedir(d);
            }
        }
        size_t cl = strlen(comp);
        if (o + cl + 2 >= sizeof out) return;
        memcpy(out + o, comp, cl); o += cl;
        if (slash) { out[o++] = '/'; p = slash + 1; } else p += len;
        out[o] = 0;
    }
    strcpy(path, out);
}

const char *hle_host_path(const char *guest, char *buf, unsigned n) {
    if (!guest) return NULL;
    const char *g = guest;
    if (((g[0] >= 'A' && g[0] <= 'Z') || (g[0] >= 'a' && g[0] <= 'z')) && g[1] == ':') g += 2;
    size_t k = 0;
    for (; *g && k + 1 < n; g++) {
        char c = *g == '\\' ? '/' : *g;
        if (c == '/' && k && buf[k - 1] == '/') continue;         /* collapse "\\" */
        buf[k++] = c;
    }
    buf[k] = 0;
    /* a game-relative path (relative, or under the game folder) that a mod provides */
    static char cwd[1024];
    static size_t cwd_len;
    if (!cwd_len && getcwd(cwd, sizeof cwd)) cwd_len = strlen(cwd);
    const char *rel = buf[0] != '/' ? buf
                    : (cwd_len && !strncmp(buf, cwd, cwd_len) && buf[cwd_len] == '/') ? buf + cwd_len + 1 : NULL;
    const char *mod = rel ? ff6_mods_lookup(rel) : NULL;
    if (mod && strlen(mod) < n) { strcpy(buf, mod); return buf; }
    if (!exists(buf)) fix_case(buf);
    return buf;
}
