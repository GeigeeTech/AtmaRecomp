/*
 * ff6_companion.c - what the second-screen companion shows (GameActivity's CompanionView, on the
 * AYN Thor's bottom screen): a JSON snapshot of the party, built on the game thread between frames
 * and copied out to Java on request.
 *
 * FF6's 2015 port keeps the SNES game's save RAM layout as one live block in FF6.exe's data
 * section, and its save files are copies of that block (NOTES.md, 2026-11-30). In the pinned
 * FF6.exe (SHA-1 235bc6bf...), SNES address $1600 is at 0x0145ADBC:
 *   $1600 + 37*i  character i: actor, graphic, 6-byte name (unused by the port), level, HP, max HP,
 *                 MP, max MP (the max values keep boost flags in their top 2 bits), experience
 *                 (3 bytes), status bytes 1 and 4, commands, stats, esper, equipment
 *   $1850 + i     character i's party bits: 0-2 party (0 = not in one), 3-4 battle slot, 5 row
 *   $1860 gil (3 bytes), $1866 steps (3 bytes), $1F64 map number (bits 0-8)
 * Names are a separate table of 27-byte UTF-8 strings at 0x01438550 (empty: not joined yet).
 * FF6_COMPANION=0 stops the snapshots.
 */
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "recomp_types.h"
#include "ff6_hle.h"

#define SNES(a)  (0x0145ADBCu + ((uint32_t)(a) - 0x1600u))
#define NAMES    0x01438550u
#define NAME_LEN 27

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static char g_snap[8192] = "{}";

static int json_str(char *o, int cap, const uint8_t *s, int max) {
    int n = 0;
    if (n < cap) o[n++] = '"';
    for (int i = 0; i < max && s[i] && n < cap - 8; i++) {
        uint8_t c = s[i];
        if (c == '"' || c == '\\') { o[n++] = '\\'; o[n++] = (char)c; }
        else if (c < 0x20) n += snprintf(o + n, cap - n, "\\u%04x", c);
        else o[n++] = (char)c;                     /* UTF-8 passes through */
    }
    if (n < cap) o[n++] = '"';
    return n;
}

static void build(unsigned frame) {
    char s[sizeof g_snap];
    int n = 0, cap = sizeof s, members = 0;
    uint32_t gil = MEM8(SNES(0x1860)) | MEM8(SNES(0x1861)) << 8 | MEM8(SNES(0x1862)) << 16;
    uint32_t steps = MEM8(SNES(0x1866)) | MEM8(SNES(0x1867)) << 8 | MEM8(SNES(0x1868)) << 16;
    n += snprintf(s + n, cap - n, "{\"v\":1,\"frame\":%u,\"map\":%u,\"gil\":%u,\"steps\":%u,\"chars\":[",
                  frame, MEM16(SNES(0x1F64)) & 0x1FF, gil, steps);
    for (int i = 0; i < 16 && n < cap - 512; i++) {
        uint32_t r = SNES(0x1600 + 37 * i);
        uint8_t bits = MEM8(SNES(0x1850 + i)), level = MEM8(r + 8);
        if (!(bits & 7) || !level || MEM8(r) == 0xFF) continue;     /* not in a party */
        n += snprintf(s + n, cap - n, "%s{\"i\":%d,\"actor\":%u,\"name\":", members++ ? "," : "", i, MEM8(r));
        n += json_str(s + n, cap - n, GPTR(NAMES + NAME_LEN * i), NAME_LEN);
        n += snprintf(s + n, cap - n,
                      ",\"lv\":%u,\"hp\":%u,\"mhp\":%u,\"mp\":%u,\"mmp\":%u,\"st1\":%u,\"st4\":%u,"
                      "\"party\":%u,\"slot\":%u,\"row\":%u}",
                      level, MEM16(r + 9), MEM16(r + 11) & 0x3FFF, MEM16(r + 13), MEM16(r + 15) & 0x3FFF,
                      MEM8(r + 20), MEM8(r + 21), bits & 7, (bits >> 3) & 3, (bits >> 5) & 1);
    }
    n += snprintf(s + n, cap - n, "]}");
    if (n >= cap) return;                               /* cannot happen with 16 records */
    pthread_mutex_lock(&g_lock);
    memcpy(g_snap, s, (size_t)n + 1);
    pthread_mutex_unlock(&g_lock);
}

/* Once per presented frame, on the game thread: a new snapshot ten times a second at 60 fps. */
void ff6_companion_frame(void) {
    static int off = -1;
    static unsigned frame;
    if (off < 0) { const char *e = getenv("FF6_COMPANION"); off = e && !strcmp(e, "0"); }
    if (off || ++frame % 6) return;
    build(frame);
}

/* The latest snapshot, for the UI thread (JNI). */
int ff6_companion_state(char *out, int cap) {
    pthread_mutex_lock(&g_lock);
    int n = snprintf(out, cap, "%s", g_snap);
    pthread_mutex_unlock(&g_lock);
    return n;
}
