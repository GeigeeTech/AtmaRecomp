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
 *   $1860 gil (3 bytes), $1866 steps (3 bytes)
 * Names are a separate table of 27-byte UTF-8 strings at 0x01438550 (empty: not joined yet).
 * The field loader at 0x00821030 uses $82 for its map number. $0803 selects the
 * player object in the field object table starting at $0867 (position at +19/+20).
 * The PC item accessor at 0x004e4180 uses a 288-slot inventory with parallel item
 * IDs and quantities. The high bit of the quantity adds 256 to the item ID.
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
#define ITEM_IDS 0x014927CCu
#define ITEM_COUNTS 0x014928ECu
#define ITEM_SLOTS 0x120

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
    uint16_t object = MEM16(SNES(0x0803));
    int x = -1, y = -1, direction = -1;
    if (object < 0x7B0 && object % 0x29 == 0) {
        x = MEM8(SNES(0x087A) + object);
        y = MEM8(SNES(0x087B) + object);
        direction = MEM8(SNES(0x087F) + object) & 3;
    }
    n += snprintf(s + n, cap - n, "{\"v\":2,\"frame\":%u,\"map\":%u,\"x\":%d,\"y\":%d,\"dir\":%d,"
                  "\"gil\":%u,\"steps\":%u,\"chars\":[",
                  frame, MEM16(SNES(0x82)) & 0x3FF, x, y, direction, gil, steps);
    for (int i = 0; i < 16 && n < cap - 512; i++) {
        uint32_t r = SNES(0x1600 + 37 * i);
        uint8_t bits = MEM8(SNES(0x1850 + i)), level = MEM8(r + 8);
        if (!(bits & 7) || !level || MEM8(r) == 0xFF) continue;     /* not in a party */
        n += snprintf(s + n, cap - n, "%s{\"i\":%d,\"actor\":%u,\"name\":", members++ ? "," : "", i, MEM8(r));
        n += json_str(s + n, cap - n, GPTR(NAMES + NAME_LEN * i), NAME_LEN);
        n += snprintf(s + n, cap - n,
                      ",\"lv\":%u,\"hp\":%u,\"mhp\":%u,\"mp\":%u,\"mmp\":%u,\"st1\":%u,\"st4\":%u,"
                      "\"party\":%u,\"slot\":%u,\"row\":%u,\"exp\":%u,"
                      "\"stats\":[%u,%u,%u,%u],\"esper\":%u,\"gear\":[%u,%u,%u,%u,%u,%u]}",
                      level, MEM16(r + 9), MEM16(r + 11) & 0x3FFF, MEM16(r + 13), MEM16(r + 15) & 0x3FFF,
                      MEM8(r + 20), MEM8(r + 21), bits & 7, (bits >> 3) & 3, (bits >> 5) & 1,
                      MEM8(r + 17) | (MEM8(r + 18) << 8) | (MEM8(r + 19) << 16),
                      MEM8(r + 26), MEM8(r + 27), MEM8(r + 28), MEM8(r + 29), MEM8(r + 30),
                      MEM8(r + 31), MEM8(r + 32), MEM8(r + 33), MEM8(r + 34), MEM8(r + 35), MEM8(r + 36));
    }
    n += snprintf(s + n, cap - n, "],\"items\":[");
    int items = 0;
    if (members) {
        for (int slot = 0; slot < ITEM_SLOTS && n < cap - 32; slot++) {
            unsigned count = MEM8(ITEM_COUNTS + slot);
            unsigned id = MEM8(ITEM_IDS + slot) | ((count & 0x80) << 1);
            if (!(count & 0x7F) || id == 0xFF || id == 0x1FF) continue;
            n += snprintf(s + n, cap - n, "%s[%u,%u]", items++ ? "," : "", id, count & 0x7F);
        }
    }
    n += snprintf(s + n, cap - n, "]}");
    if (n >= cap) return;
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
