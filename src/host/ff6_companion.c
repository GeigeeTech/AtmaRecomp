/*
 * ff6_companion.c - the second-screen companion (GameActivity's CompanionView, on the AYN Thor's
 * bottom screen): a JSON snapshot of the game built on the game thread between frames and copied
 * out to Java on request, and the panel's settings (speed, random battles) applied there too.
 *
 * FF6's 2015 port keeps the SNES game's RAM layout as one live block in FF6.exe's data section
 * (NOTES.md, 2026-11-30 and 2026-12-01). In the pinned FF6.exe (SHA-1 235bc6bf...), SNES address
 * $1600 is at 0x0145ADBC, and the block runs down to $0000 and up through the battle RAM:
 *   $021B-$021D  play time, live (hours, minutes, seconds); $1863 is only the copy a save writes
 *   $0803        selects the player object in the field object table at $0867 (x/y at +19/+20)
 *   $1600 + 37*i character i: actor, graphic (its portrait: Graphic/Ui/Face_M/F_<gfx>000_M.png),
 *                6-byte name (unused by the port), level, HP, max HP, MP, max MP (the max values
 *                keep boost flags in their top 2 bits), experience (3 bytes), status bytes 1 and 4,
 *                commands, stats, esper, equipment
 *   $1850 + i    character i's party bits: 0-2 party (0 = not in one), 3-4 battle slot, 5 row
 *   $1860 gil (3 bytes), $1866 steps (3 bytes), $1F64 map number (the field loader uses $82)
 *   $1A69-$1A6C espers, $1CF7 Bushido, $1D28 Blitzes, $1D29-$1D2B Lores, $1D2C-$1D4B Rages,
 *                $1D4C Dances (bits: known)
 *   $1EBA-$1EBC  key items (bits, in the order of the game's key item names; not yet checked
 *                against a save that has any)
 *   $1F6E        the random-encounter counter: steps add to it and a battle resets it
 *   battle RAM   filled with 0xFF outside battle. $3A76 is the number of party members fighting;
 *                entities 0-3 are the party (by battle slot), 4-9 the monsters: $33A8 monster
 *                ID, $3BF4 HP, $3C08 MP, $3C1C max HP, $3C30 max MP (16-bit each)
 * Names are a separate table of 27-byte UTF-8 strings at 0x01438550 (empty: not joined yet).
 * The PC item accessor at 0x004e4180 uses a 288-slot inventory with parallel item IDs and
 * quantities. The high bit of the quantity adds 256 to the item ID.
 *
 * The frame limiter (0x0045FEF0) waits out the period FF6's frame-rate mode picks from a table of
 * doubles at 0x0121ECF0 (1/120, 1/60, 1/30, 1/20, 1/15, 1/5); dividing those runs the whole game
 * faster, with the buffer swap no longer waiting for the display.
 * FF6_COMPANION=0 stops the snapshots.
 */
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "recomp_types.h"
#include "ff6_boot.h"
#include "ff6_hle.h"

#define SNES(a)  (0x0145ADBCu + ((uint32_t)(a) - 0x1600u))
#define NAMES    0x01438550u
#define NAME_LEN 27
#define ITEM_IDS 0x014927CCu
#define ITEM_COUNTS 0x014928ECu
#define ITEM_SLOTS 0x120
#define KEY_ITEMS 19
#define FRAME_PERIODS 0x0121ECF0u
#define FRAME_MODES 6

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static char g_snap[16384] = "{}";

/* FF6's quicksave (0x004E78A0, cdecl, no arguments): it gathers the whole game state (the GBA
 * memory map the port keeps, 0x2400 bytes) into 0x014937BC, stores it in the save container's
 * Continue slot (0x004EF9E0: slot 5, 0x6410 bytes from 0x19AC0), sets that slot's checksum and
 * time, and writes the container (0x004EF6F0 -> 0x004E2E30, synchronous). The File save
 * (0x004E7A40) only takes slots 0-4. */
#define QUICKSAVE 0x004E78A0u

/* The panel's settings: requested on the UI thread, applied on the game thread. */
static atomic_int g_want_speed = 1, g_want_noenc = 0, g_want_save = 0;
static int g_speed = 1, g_noenc, g_done_save, g_saves, g_refused;
static double g_periods[FRAME_MODES];
static int g_periods_saved;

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

static int bits(uint32_t addr, int bytes) {
    int n = 0;
    for (int i = 0; i < bytes; i++) n += __builtin_popcount(MEM8(addr + i));
    return n;
}

static int in_battle(void) {
    uint8_t fighting = MEM8(SNES(0x3A76));
    return fighting >= 1 && fighting <= 4;
}

/* The live play time in seconds ($021B-$021D). */
unsigned ff6_companion_play_seconds(void) {
    return MEM8(SNES(0x021B)) * 3600u + MEM8(SNES(0x021C)) * 60u + MEM8(SNES(0x021D));
}

/* Someone is in a party. Note the title screen plays the opening with its own party, so this
 * alone does not mean a save was loaded. */
int ff6_companion_party_ready(void) {
    for (int i = 0; i < 16; i++) {
        uint32_t r = SNES(0x1600 + 37 * i);
        if ((MEM8(SNES(0x1850 + i)) & 7) && MEM8(r + 8) && MEM8(r) != 0xFF) return 1;
    }
    return 0;
}

static void build(unsigned frame) {
    char s[sizeof g_snap];
    int n = 0, cap = sizeof s, members = 0, battle = in_battle();
    uint32_t gil = MEM8(SNES(0x1860)) | MEM8(SNES(0x1861)) << 8 | MEM8(SNES(0x1862)) << 16;
    uint32_t steps = MEM8(SNES(0x1866)) | MEM8(SNES(0x1867)) << 8 | MEM8(SNES(0x1868)) << 16;
    uint32_t seconds = MEM8(SNES(0x021B)) * 3600u + MEM8(SNES(0x021C)) * 60u + MEM8(SNES(0x021D));
    unsigned map = MEM16(SNES(0x1F64)) & 0x1FF;
    uint16_t object = MEM16(SNES(0x0803));
    int x = -1, y = -1, direction = -1;
    if (object < 0x7B0 && object % 0x29 == 0) {
        x = MEM8(SNES(0x087A) + object);
        y = MEM8(SNES(0x087B) + object);
        direction = MEM8(SNES(0x087F) + object) & 3;
    }
    for (int i = 0; i < 16; i++) {
        uint32_t r = SNES(0x1600 + 37 * i);
        if ((MEM8(SNES(0x1850 + i)) & 7) && MEM8(r + 8) && MEM8(r) != 0xFF) members++;
    }
    n += snprintf(s + n, cap - n, "{\"v\":3,\"ready\":%d,\"mode\":\"%s\",\"frame\":%u,\"map\":%u,"
                  "\"x\":%d,\"y\":%d,\"dir\":%d,\"gil\":%u,\"steps\":%u,\"time\":%u,"
                  "\"speed\":%d,\"noenc\":%d,\"saved\":%d,\"refused\":%d,\"chars\":[",
                  members > 0, battle ? "battle" : map <= 1 ? "world" : "field", frame,
                  MEM16(SNES(0x82)) & 0x3FF, x, y, direction, gil, steps, seconds, g_speed, g_noenc,
                  g_saves, g_refused);
    members = 0;
    for (int i = 0; i < 16 && n < cap - 512; i++) {
        uint32_t r = SNES(0x1600 + 37 * i);
        uint8_t party = MEM8(SNES(0x1850 + i)), level = MEM8(r + 8);
        if (!(party & 7) || !level || MEM8(r) == 0xFF) continue;     /* not in a party */
        int slot = (party >> 3) & 3;
        unsigned hp = MEM16(r + 9), mhp = MEM16(r + 11) & 0x3FFF, mp = MEM16(r + 13), mmp = MEM16(r + 15) & 0x3FFF;
        if (battle && MEM16(SNES(0x3C1C) + 2 * slot) != 0xFFFF) {       /* the fight's own numbers */
            hp = MEM16(SNES(0x3BF4) + 2 * slot);
            mhp = MEM16(SNES(0x3C1C) + 2 * slot);
            mp = MEM16(SNES(0x3C08) + 2 * slot);
            mmp = MEM16(SNES(0x3C30) + 2 * slot);
        }
        n += snprintf(s + n, cap - n, "%s{\"i\":%d,\"actor\":%u,\"gfx\":%u,\"name\":", members++ ? "," : "",
                      i, MEM8(r), MEM8(r + 1));
        n += json_str(s + n, cap - n, GPTR(NAMES + NAME_LEN * i), NAME_LEN);
        n += snprintf(s + n, cap - n,
                      ",\"lv\":%u,\"hp\":%u,\"mhp\":%u,\"mp\":%u,\"mmp\":%u,\"st1\":%u,\"st4\":%u,"
                      "\"party\":%u,\"slot\":%u,\"row\":%u,\"exp\":%u,"
                      "\"stats\":[%u,%u,%u,%u],\"esper\":%u,\"gear\":[%u,%u,%u,%u,%u,%u]}",
                      level, hp, mhp, mp, mmp, MEM8(r + 20), MEM8(r + 21), party & 7, slot, (party >> 5) & 1,
                      MEM8(r + 17) | (MEM8(r + 18) << 8) | (MEM8(r + 19) << 16),
                      MEM8(r + 26), MEM8(r + 27), MEM8(r + 28), MEM8(r + 29), MEM8(r + 30),
                      MEM8(r + 31), MEM8(r + 32), MEM8(r + 33), MEM8(r + 34), MEM8(r + 35), MEM8(r + 36));
    }
    n += snprintf(s + n, cap - n, "],\"items\":[");
    int items = 0;
    if (members) {
        for (int slot = 0; slot < ITEM_SLOTS && n < cap - 64; slot++) {
            unsigned count = MEM8(ITEM_COUNTS + slot);
            unsigned id = MEM8(ITEM_IDS + slot) | ((count & 0x80) << 1);
            if (!(count & 0x7F) || id == 0xFF || id == 0x1FF) continue;
            n += snprintf(s + n, cap - n, "%s[%u,%u]", items++ ? "," : "", id, count & 0x7F);
        }
    }
    n += snprintf(s + n, cap - n, "],\"keys\":[");
    for (int k = 0, first = 1; members && k < KEY_ITEMS; k++) {
        if (MEM8(SNES(0x1EBA) + k / 8) & (1 << (k % 8))) {
            n += snprintf(s + n, cap - n, "%s%d", first ? "" : ",", k);
            first = 0;
        }
    }
    n += snprintf(s + n, cap - n, "],\"counters\":{\"espers\":%d,\"bushido\":%d,\"blitz\":%d,\"lores\":%d,"
                  "\"rages\":%d,\"dances\":%d},\"foes\":[",
                  bits(SNES(0x1A69), 4), bits(SNES(0x1CF7), 1), bits(SNES(0x1D28), 1),
                  bits(SNES(0x1D29), 3), bits(SNES(0x1D2C), 32), bits(SNES(0x1D4C), 1));
    for (int e = 4, first = 1; battle && e < 10 && n < cap - 64; e++) {
        unsigned id = MEM16(SNES(0x33A8) + 2 * e), mhp = MEM16(SNES(0x3C1C) + 2 * e);
        if (id == 0xFFFF || mhp == 0xFFFF) continue;
        n += snprintf(s + n, cap - n, "%s{\"id\":%u,\"hp\":%u,\"mhp\":%u}", first ? "" : ",",
                      id, MEM16(SNES(0x3BF4) + 2 * e), mhp);
        first = 0;
    }
    n += snprintf(s + n, cap - n, "]}");
    if (n >= cap) return;
    pthread_mutex_lock(&g_lock);
    memcpy(g_snap, s, (size_t)n + 1);
    pthread_mutex_unlock(&g_lock);
}

/* Speed s: every frame period divided by s, and no waiting for the display above 1x. */
static void apply_speed(int s) {
    double *periods = GPTR(FRAME_PERIODS);
    if (!g_periods_saved) {                     /* as loaded, with any exe patch (60 FPS chocobo) */
        memcpy(g_periods, periods, sizeof g_periods);
        g_periods_saved = 1;
    }
    for (int i = 0; i < FRAME_MODES; i++) periods[i] = g_periods[i] / s;
    ff6_sdl_vsync(s == 1);
    g_speed = s;
    ff6_log("companion: speed %dx", s);
}

/* Once per presented frame, on the game thread: the panel's settings, and a new snapshot ten
 * times a second at 60 fps. */
void ff6_companion_frame(void) {
    static int off = -1;
    static unsigned frame;
    if (off < 0) { const char *e = getenv("FF6_COMPANION"); off = e && !strcmp(e, "0"); }
    if (off) return;
    int speed = atomic_load(&g_want_speed);
    if (speed != g_speed && speed >= 1 && speed <= 4) apply_speed(speed);
    int noenc = atomic_load(&g_want_noenc);
    if (noenc != g_noenc) { g_noenc = noenc; ff6_log("companion: random battles %s", noenc ? "off" : "on"); }
    if (g_noenc && !in_battle()) MEM16(SNES(0x1F6E)) = 0;
    int save = atomic_load(&g_want_save);
    if (save != g_done_save) {                  /* between frames: the state is consistent */
        g_done_save = save;
        if (!in_battle() && ff6_companion_party_ready()) {
            hle_call_guest(QUICKSAVE, 0, NULL);
            g_saves++;
            ff6_log("companion: quicksaved to the Continue slot (%d this run)", g_saves);
        } else {
            g_refused++;
            ff6_log("companion: save refused (%s)", in_battle() ? "in battle" : "no game loaded");
        }
        build(frame);                           /* the panel learns at once */
    }
    if (++frame % (6 * g_speed)) return;
    build(frame);
}

/* The panel's settings (JNI, UI thread). */
void ff6_companion_set(int what, int value) {
    if (what == FF6_PANEL_SPEED) atomic_store(&g_want_speed, value);
    else if (what == FF6_PANEL_NO_ENCOUNTERS) atomic_store(&g_want_noenc, value != 0);
    else if (what == FF6_PANEL_SAVE) atomic_fetch_add(&g_want_save, 1);
}

/* The latest snapshot, for the UI thread (JNI). */
int ff6_companion_state(char *out, int cap) {
    pthread_mutex_lock(&g_lock);
    int n = snprintf(out, cap, "%s", g_snap);
    pthread_mutex_unlock(&g_lock);
    return n;
}
