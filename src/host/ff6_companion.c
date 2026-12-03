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
 * The frame limiter (0x0045FEF0) picks its period from the table at 0x0121ECF0. The battle
 * speed toggle divides those periods during combat and disables waiting for the display.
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
#include "ff6_mods.h"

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

/* FF6's quicksave serializer packs the live state, commits it to Continue and starts the
 * container write without leaving the field. The save manager at 0x01438B98 holds the live
 * container pointer, and 0x004EF6F0 increments its revision when committing a save. */
#define QUICKSAVE 0x004E78A0u
#define SAVE_CONTAINER_PTR 0x01438B98u
#define SAVE_REVISION 0x44u
#define CONTINUE_AT 0x19AC0u
#define CONTINUE_SIZE 0x6410u
#define AUTOSAVE_INTERVAL 60u

/* The field loop checks $59 before returning to its scene initializer. Mode 9 in $0200
 * enters the game's Continue path, including the normal map and renderer setup. */
#define FIELD_RESTART_FLAG SNES(0x0059)
#define SAME_MAP_RELOAD SNES(0x0058)
#define LOAD_MODE SNES(0x0200)
#define CONTINUE_SELECTION SNES(0x0205)
#define CONTINUE_MODE 9
#define FIELD_CHECK_RESTART 0x006F60DAu
#define FIELD_INIT 0x006F64D4u
#define CONTINUE_READ 0x00827CEEu
#define CONTINUE_PROMPT 0x00827E1Cu
#define FIELD_SCROLL_INIT 0x007AD0E1u
#define SAVED_MAP SNES(0x1F64)
#define FIELD_PARTY_OBJECT SNES(0x0803)
#define FIELD_OBJECTS SNES(0x0867)
#define FIELD_SCROLL_TILE SNES(0x0541)
#define FIELD_SCROLL_BOUNDS SNES(0x062C)

static int g_next_load, g_want_load;
static unsigned char g_pending_slot[CONTINUE_SIZE];  /* protected by g_lock */
static int g_active_load, g_done_load;
static unsigned char g_load_slot[CONTINUE_SIZE];     /* game thread only */
static const char *g_load_error = "";
static int g_load_read;
static int g_center_field_camera;
static int g_continue_prompt_open;
static int g_confirmed_launcher_continue;
static int g_field_ready;
static unsigned g_last_autosave;
static int g_background_save_pending;

/* The panel's settings: requested on the UI thread, applied on the game thread. */
static atomic_int g_fast_battle, g_want_noenc, g_want_save;
static int g_speed = 1, g_noenc, g_done_save;
static uint32_t g_save_revision;
static const char *g_save_error = "";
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

int ff6_companion_in_battle(void) { return in_battle(); }

/* The menu dispatcher (0x004DDED0: main menu, Items, shops, saves...) is called from one place,
 * 0x0046C57B, and runs for as long as a menu is open. */
#define MENU_SESSION 0x0046C57Bu
static int g_menu_open;

static void menu_session(void) {
    g_menu_open++;
    recomp_lookup(0x004DDED0u)();
    g_menu_open--;
}

int ff6_companion_menu_open(void) { return g_menu_open > 0; }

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
                  "\"speed\":%d,\"battleSpeed\":%d,\"noenc\":%d,\"saveRequest\":%d,\"saveRevision\":%u,\"saveError\":\"%s\","
                  "\"loadRequest\":%d,\"loadError\":\"%s\",\"menu\":%d,\"cparty\":%u,\"chars\":[",
                  members > 0, battle ? "battle" : map <= 1 ? "world" : "field", frame,
                  MEM16(SNES(0x82)) & 0x3FF, x, y, direction, gil, steps, seconds, g_speed,
                  atomic_load(&g_fast_battle) ? 4 : 1, g_noenc,
                  g_done_save, g_save_revision, g_save_error, g_done_load, g_load_error, g_menu_open > 0,
                  MEM8(SNES(0x1A6D)));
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
    n += snprintf(s + n, cap - n, "]");
    if (n < cap - 512) n += ff6_battle_menu_json(s + n, cap - n);
    n += snprintf(s + n, cap - n, "}");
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
    ff6_log("battle speed: %dx", s);
}

void ff6_toggle_battle_speed(void) {
    atomic_fetch_xor(&g_fast_battle, 1);
}

/* Runs before the field loop tests its restart flag, outside its update and draw calls. */
static void field_check_restart(void) {
    g_field_ready = 1;
    pthread_mutex_lock(&g_lock);
    if (g_want_load && !g_active_load && !in_battle() && ff6_companion_party_ready()) {
        g_active_load = g_want_load;
        memcpy(g_load_slot, g_pending_slot, CONTINUE_SIZE);
        g_want_load = 0;
        MEM8(FIELD_RESTART_FLAG) = 1;
        ff6_log("companion: field reload requested");
    }
    pthread_mutex_unlock(&g_lock);
    recomp_lookup(0x00439C50u)();
}

static void field_init(void) {
    g_field_ready = 0;
    if (g_active_load) {
        MEM8(LOAD_MODE) = CONTINUE_MODE;
        g_load_read = 0;
        g_center_field_camera = 0;
    }
    recomp_lookup(0x00827680u)();
    /* A Continue slot can carry the entrance scroll state. Rebuild the scroll range around
     * the restored party whether the quicksave came from the launcher or companion. */
    if (g_confirmed_launcher_continue || (g_active_load && g_load_read)) {
        MEM8(SAME_MAP_RELOAD) = 0;
        g_center_field_camera = (MEM16(SAVED_MAP) & 0x1ffu) >= 3;
    }
    g_confirmed_launcher_continue = 0;
    if (g_active_load) {
        g_done_load = g_active_load;
        g_active_load = 0;
        g_load_error = g_load_read ? "" : "restore failed";
        ff6_log("companion: field reload %s", g_load_read ? "complete" : "failed");
    }
}

/* The game's Continue reader copies its state synchronously. Substitute the kept state for
 * that read only, so the slot in the game's save container keeps its original contents. */
static void continue_read(void) {
    if (!g_active_load) {
        recomp_lookup(0x004E4510u)();
        return;
    }
    void *slot = GPTR(MEM32(SAVE_CONTAINER_PTR) + CONTINUE_AT);
    unsigned char original[CONTINUE_SIZE];
    memcpy(original, slot, CONTINUE_SIZE);
    memcpy(slot, g_load_slot, CONTINUE_SIZE);
    recomp_lookup(0x004E4510u)();
    memcpy(slot, original, CONTINUE_SIZE);
    g_load_read = g_eax == 0;
    ff6_log("companion: restored quicksave (guest result 0x%08X)", g_eax);
}

static void continue_prompt(void) {
    if (g_active_load && g_load_read) {
        /* The panel has already chosen and restored its snapshot. A zero menu result also
         * skips the initializer's later read from the live Continue slot. */
        MEM8(CONTINUE_SELECTION) = 0;
        RET(0, 0);
    }
    g_continue_prompt_open = 1;
    recomp_lookup(0x004EA2B0u)();
    g_continue_prompt_open = 0;
    const char *autoload = getenv("FF6_AUTOLOAD");
    g_confirmed_launcher_continue = autoload && *autoload == 'c' && MEM8(CONTINUE_SELECTION) == 0;
}

int ff6_continue_prompt_open(void) { return g_continue_prompt_open; }

static uint8_t camera_tile(uint16_t pixels, uint32_t bounds) {
    uint8_t tile = pixels >> 4;
    uint8_t min = MEM8(bounds), max = MEM8(bounds + 1);
    if (tile < min) return min;
    if (tile > max) return max;
    return tile;
}

static void field_scroll_init(void) {
    if (g_center_field_camera) {
        g_center_field_camera = 0;
        /* A Continue slot can keep the map entrance in $1FC0 even after restoring the party
         * elsewhere. Start the map's scroll initialization at the restored object's position. */
        uint32_t party = FIELD_OBJECTS + MEM16(FIELD_PARTY_OBJECT);
        uint8_t x = camera_tile(MEM16(party + 3), FIELD_SCROLL_BOUNDS);
        uint8_t y = camera_tile(MEM16(party + 6), FIELD_SCROLL_BOUNDS + 2);
        MEM8(FIELD_SCROLL_TILE) = x;
        MEM8(FIELD_SCROLL_TILE + 1) = y;
        ff6_log("companion: centered field camera at (%u, %u)", x, y);
    }
    recomp_lookup(0x008040D0u)();
}

void ff6_companion_install(void) {
    ff6_callsite_install(FIELD_CHECK_RESTART, field_check_restart);
    ff6_callsite_install(FIELD_INIT, field_init);
    ff6_callsite_install(CONTINUE_READ, continue_read);
    ff6_callsite_install(CONTINUE_PROMPT, continue_prompt);
    ff6_callsite_install(FIELD_SCROLL_INIT, field_scroll_init);
    ff6_callsite_install(MENU_SESSION, menu_session);
}

int ff6_companion_load(const unsigned char *data, int size) {
    if (size != CONTINUE_SIZE) return 0;
    pthread_mutex_lock(&g_lock);
    memcpy(g_pending_slot, data, CONTINUE_SIZE);
    int request = ++g_next_load;
    g_want_load = request;
    pthread_mutex_unlock(&g_lock);
    return request;
}

int ff6_companion_cancel_load(int request) {
    pthread_mutex_lock(&g_lock);
    int pending = g_want_load == request;
    if (pending) g_want_load = 0;
    pthread_mutex_unlock(&g_lock);
    return pending;
}

static int quicksave(void) {
    if (!MEM32(SAVE_CONTAINER_PTR)) return 0;
    /* The game's Quicksave command copies the live play clock into saved RAM. */
    memcpy(GPTR(SNES(0x1863)), GPTR(SNES(0x021B)), 3);
    if (hle_call_guest(QUICKSAVE, 0, NULL) != 0) return 0;
    g_save_revision = MEM32(MEM32(SAVE_CONTAINER_PTR) + SAVE_REVISION);
    return 1;
}

static int autosave_ready(void) {
    return g_field_ready && !MEM8(FIELD_RESTART_FLAG) && !g_active_load &&
           !g_continue_prompt_open && !in_battle() && ff6_companion_party_ready();
}

static void autosave(unsigned seconds, const char *reason) {
    g_last_autosave = seconds;
    if (quicksave()) {
        g_background_save_pending = 0;
        ff6_log("autosave: %s (Continue revision %u)", reason, g_save_revision);
    } else {
        ff6_log("autosave: %s save failed", reason);
    }
}

/* SDL delivers this on the game thread before its Android event pump suspends the game. */
void ff6_autosave_background(void) {
    unsigned seconds = ff6_companion_play_seconds();
    if (seconds && autosave_ready()) {
        autosave(seconds, "background");
    } else if (seconds && g_field_ready) {
        g_background_save_pending = 1;
    }
}

static void autosave_frame(void) {
    if (g_menu_open || !autosave_ready()) return;
    unsigned seconds = ff6_companion_play_seconds();
    if (!seconds) return;
    if (!g_last_autosave || seconds < g_last_autosave) g_last_autosave = seconds;
    if (g_background_save_pending) {
        /* A background save deferred during a battle or transition can run when it is safe. */
        g_background_save_pending = 0;
        autosave(seconds, "after resume");
    } else if (seconds - g_last_autosave >= AUTOSAVE_INTERVAL) {
        autosave(seconds, "periodic");
    }
}

/* Once per presented frame, on the game thread: the panel's settings, and a new snapshot ten
 * times a second at 60 fps. */
void ff6_companion_frame(void) {
    static int off = -1;
    static unsigned frame;
    if (off < 0) { const char *e = getenv("FF6_COMPANION"); off = e && !strcmp(e, "0"); }
    autosave_frame();
    int speed = in_battle() && atomic_load(&g_fast_battle) ? 4 : 1;
    if (speed != g_speed) apply_speed(speed);
    if (off) return;
    int noenc = atomic_load(&g_want_noenc);
    if (noenc != g_noenc) { g_noenc = noenc; ff6_log("companion: random battles %s", noenc ? "off" : "on"); }
    if (g_noenc && !in_battle()) MEM16(SNES(0x1F6E)) = 0;
    ff6_battle_menu_frame();
    int save = atomic_load(&g_want_save);
    if (save != g_done_save) {                  /* between frames: the state is consistent */
        g_done_save = save;
        g_save_error = "";
        if (in_battle()) {
            g_save_error = "battle";
        } else if (!ff6_companion_party_ready() || !ff6_companion_play_seconds()) {
            g_save_error = "no game";
        } else if (quicksave()) {
            g_last_autosave = ff6_companion_play_seconds();
            ff6_log("companion: quicksave submitted (revision %u)", g_save_revision);
        } else {
            g_save_error = "write failed";
        }
        if (*g_save_error) ff6_log("companion: quicksave refused (%s)", g_save_error);
        build(frame);                           /* the panel learns at once */
    }
    if (++frame % (6 * g_speed)) return;
    build(frame);
}

/* The panel's settings (JNI, UI thread). */
int ff6_companion_set(int what, int value) {
    if (what == FF6_PANEL_SPEED) ff6_toggle_battle_speed();
    else if (what == FF6_PANEL_NO_ENCOUNTERS) atomic_store(&g_want_noenc, value != 0);
    else if (what == FF6_PANEL_SAVE) return atomic_fetch_add(&g_want_save, 1) + 1;
    else if (what == FF6_PANEL_BATTLE) return ff6_battle_menu_request(value >> 16, (int)(value & 0xFFFF));
    else if (what == FF6_PANEL_AUTO) return ff6_battle_auto(value);
    else if (what == FF6_PANEL_SOUND) return ff6_battle_sound(value);
    return 0;
}

/* The latest snapshot, for the UI thread (JNI). */
int ff6_companion_state(char *out, int cap) {
    pthread_mutex_lock(&g_lock);
    int n = snprintf(out, cap, "%s", g_snap);
    pthread_mutex_unlock(&g_lock);
    return n;
}
