/*
 * ff6_companion.c - the game thread builds a snapshot for the companion between frames and
 * applies the panel's commands. Java reads that snapshot on request.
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
 *   $1869 + 64*i character i's spells (54, in the SNES order; 0xFF learned, else percent). This
 *                is the SNES inventory's place: the port keeps its items, and the espers, apart
 *   $1CF7 Bushido, $1D28 Blitzes, $1D29-$1D2B Lores, $1D2C-$1D4B Rages, $1D4C Dances (bits: known)
 *   $1EBA-$1EBC  key items (bits, in the order of the game's key item names; not yet checked
 *                against a save that has any)
 *   $1F6E        the random-encounter counter: steps add to it and a battle resets it. A
 *                battle starts when a random byte is below its high byte (encounters_frame)
 *   battle RAM   filled with 0xFF outside battle. $3A76 is the number of party members fighting;
 *                entities 0-3 are the party (by battle slot), 4-9 the monsters: $33A8 monster
 *                ID, $3BF4 HP, $3C08 MP, $3C1C max HP, $3C30 max MP (16-bit each)
 * Names are a separate table of 27-byte UTF-8 strings at 0x01438550 (empty: not joined yet).
 * The PC item accessor at 0x004e4180 uses a 288-slot inventory with parallel item IDs and
 * quantities. The high bit of the quantity adds 256 to the item ID. The esper bits (SNES order:
 * Ramuh is bit 0) are the 16 bytes before the item IDs.
 *
 * The frame limiter (0x0045FEF0) picks its period from the table at 0x0121ECF0. The battle
 * speed toggle divides those periods during combat and disables waiting for the display.
 * The snapshot also provides state to the in-game settings, even when the companion is hidden.
 */
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include "recomp_types.h"
#include "guest_alloc.h"
#include "ff6_boot.h"
#include "ff6_cheats.h"
#include "ff6_hle.h"
#include "ff6_mods.h"

#define SNES(a)  (0x0145ADBCu + ((uint32_t)(a) - 0x1600u))
#define NAMES    0x01438550u
#define NAME_LEN 27
#define ITEM_IDS 0x014927CCu
#define ITEM_COUNTS 0x014928ECu
#define ITEM_SLOTS 0x120
#define ESPERS (ITEM_IDS - 0x10u)       /* bits; a save's Continue slot keeps them before the items too */
#define SPELLS 0x1869                   /* 64 bytes a character, 54 spells, 0xFF learned (ff6_cheats.c) */
#define SPELL_COUNT 54
#define MAGIC_USERS 12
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
#define AUTOSAVE_INTERVAL 60u                /* seconds of play per minute of the setting */

/* Autosave keeps its own slot, so the player's Continue quicksave survives it. It runs the game's
 * quicksave with the container write (0x004E2E30, called by the commit at 0x004EF73B) skipped,
 * copies the Continue slot it built, and puts the container back as it was. The save manager
 * (0x01438B98) holds the live container at +0 and, at +0x10, which of the two container copies
 * the next write replaces. The Continue slot's Unix time is at +0x23F38 in the container.
 * The slot goes to FF6_STATES_DIR/autosave.ff6slot, the launcher's Save States folder
 * (SaveStates.java). FF6_AUTOSAVE=0 turns autosave off. */
#define SAVE_MANAGER 0x01438B98u
#define SAVE_NEXT_COPY (SAVE_MANAGER + 0x10u)
#define CONTAINER_SIZE 0x23F50u
#define CONTINUE_TIME 0x23F38u
#define SAVE_WRITE 0x004EF73Bu
#define AUTOSAVE_FILE "autosave.ff6slot"

/* When autosave may run: where the game itself would let the player open the main menu, which
 * is also where its stock Quicksave can happen. The field's menu check (0x008285B0) and the
 * world map's controller (0x006DFD00) reach these calls only after every condition but the
 * button has passed: no event running, no fade or map load, menus not disabled, and the party
 * standing still under the player's control. */
#define MENU_OK_FIELD 0x0082931Eu
#define MENU_OK_WORLD 0x006E07D8u

/* The field loop checks $59 before returning to its scene initializer. Mode 9 in $0200
 * enters the game's Continue path, including the normal map and renderer setup. */
#define FIELD_RESTART_FLAG SNES(0x0059)
#define SAME_MAP_RELOAD SNES(0x0058)
#define LOAD_MODE SNES(0x0200)
#define CONTINUE_SELECTION SNES(0x0205)
#define CONTINUE_MODE 9
#define FIELD_CHECK_RESTART 0x006F60DAu
#define FIELD_INIT 0x006F64D4u
/* The scene initializer reads the Continue slot twice: once at CONTINUE_READ, and again at
 * CONTINUE_READ_YES once the prompt's answer ($0205) is Yes (0). Both go through continue_read. */
#define CONTINUE_READ 0x00827CEEu
#define CONTINUE_READ_YES 0x0082812Du
#define CONTINUE_PROMPT 0x00827E1Cu
#define FIELD_SCROLL_INIT 0x007AD0E1u
#define SAVED_MAP SNES(0x1F64)
#define FIELD_PARTY_OBJECT SNES(0x0803)
#define FIELD_OBJECTS SNES(0x0867)
#define FIELD_SCROLL_TILE SNES(0x0541)
#define FIELD_SCROLL_BOUNDS SNES(0x062C)

/* Load anywhere. The field reloads in place where the game would let the player open its menu
 * (the same rule as its Quicksave): no scene running, the party standing still. Anywhere else (a
 * battle, a menu, the world map, the title) the panel's request is answered "restart" at once, and
 * on the field after LOAD_WAIT_MS (a scene, a door): GameActivity then starts the game again
 * straight into the save, through the title's Continue as the launcher's Save States does. */
#define LOAD_WAIT_MS 1000.0

static int g_next_load, g_want_load;
static int g_load_seen;                    /* the request load_frame is timing */
static double g_load_seen_ms;
static unsigned g_field_check_at;          /* g_frames + 1 when the field loop last tested $59 */
static unsigned char g_pending_slot[CONTINUE_SIZE];  /* protected by g_lock */
static int g_active_load, g_done_load;
static unsigned char g_load_slot[CONTINUE_SIZE];     /* game thread only */
static const char *g_load_error = "";
static int g_load_read;
static int g_center_field_camera;
static int g_continue_prompt_open;
static unsigned g_last_autosave;
static int g_background_save_pending;
static unsigned g_frames;                  /* presented frames (game thread) */
static unsigned g_menu_ok_at;              /* g_frames + 1 when the game last allowed its menu */
static int g_capture_save;                 /* 1 during an autosave's quicksave, 2 once captured */
static atomic_int g_autosaves;             /* autosaves written, for the launcher's notice */

/* Launching from the autosave (FF6_CONTINUE_FILE): the title's Continue reads this slot instead
 * of the container's. It stays in the container's Continue slot until the game has finished
 * loading, then the player's own quicksave goes back. */
static unsigned char g_launch_slot[CONTINUE_SIZE], g_launch_original[CONTINUE_SIZE];
static int g_launch_ready, g_launch_swapped, g_launch_answered;

/* The panel's settings: requested on the UI thread, applied on the game thread. g_boost: the
 * launcher's autoload runs the whole game this fast until the chosen save is loaded. */
static atomic_int g_battle_speed = 1, g_game_speed = 1, g_want_encounters = 100, g_want_save, g_boost = 1;
static int g_speed = 1, g_encounters = 100, g_done_save;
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

const char *ff6_companion_scene(void) {
    return in_battle() ? "battle" : (MEM16(SNES(0x1F64)) & 0x1FF) <= 1 ? "world" : "field";
}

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

/* Party numbers. The game's party table (0x00476040; its base is SNES $1600) keeps the current
 * party at +0x6F5, i.e. $1CF5 in this port; the SNES game's $1A6D is something else here. Its slot
 * lookup (0x00475D50) takes a member's party bits as 1-3, with 4 counted as 3; the snapshot
 * numbers members the same way, so "cparty" picks out exactly the members the game's Items menu
 * (and the companion's field items, which go through that lookup) act on. */
#define CURRENT_PARTY 0x1CF5
static unsigned party_number(uint8_t bits) {
    bits &= 7;
    return bits == 4 ? 3u : bits;
}

/* Window Pattern (Config), for the companion's colors, read as the game picks its window (0x005CA460):
 * while the game's mode object (UI_MODE) has 1 at +0x4C (the field, battles) it is SNES $1D4E & 0x1F
 * (0x00476A70); in the menus it is the party object's copy (0x00476040, 0x3CC bytes on the guest heap,
 * +0x312), which Config changes as the player picks and which is filled in from $1D4E when a menu
 * opens (outside the menus it can still hold 0). 0-5 are the stock window recolored in hue (0x0056A7B0
 * and its table at 0x01254620: +0, +60, +140, +110, -90 degrees, then gray); 6-11 are the
 * Common_Bg_Wallpaper_a-f pictures. -1 when neither can be read. */
#define UI_MODE 0x01CA89B8u
#define PARTY_OBJECT 0x01430C24u
#define PARTY_OBJECT_SIZE 0x3CCu
#define WINDOW_PATTERN 0x312u
static int guest_object(uint32_t a, uint32_t size) {      /* on the guest heap or in FF6.exe's image */
    static uint32_t lo, hi;
    if (!hi) guest_alloc_arena(&lo, &hi);
    return (a >= lo && a + size <= hi) || (a >= 0x00400000u && a + size <= 0x01E14000u);
}

static int window_pattern(void) {
    const uint32_t mode = MEM32(UI_MODE), p = MEM32(PARTY_OBJECT);
    unsigned w;
    if (guest_object(mode, 0x50) && MEM32(mode + 0x4C) == 1) w = MEM8(SNES(0x1D4E)) & 0x1F;
    else if (guest_object(p, PARTY_OBJECT_SIZE)) w = MEM8(p + WINDOW_PATTERN);
    else return -1;
    return w < 12 ? (int)w : -1;
}

/* The companion map's world fields (CompanionView): the player on the world map in 1/16 tiles
   (walking and the chocobo step whole tiles at $E0/$E2; the airship flies at $34/$38), the
   facing at $F6, the vehicle ($11FA & 3: 0 on foot, 2 chocobo, else the airship), the parked
   airship ($1F62/$1F63), and the switch bytes from $1E40 (treasure, then map, then NPC switches)
   that the map's chests and story guide read. Outside the world map the position is -1. */
static int world_json(char *o, int cap, unsigned map, int battle) {
    int n = 0, wx = -1, wy = -1, dir = -1, vehicle = -1;
    if (cap < 700) return 0;
    if (!battle && map <= 1) {
        unsigned v = MEM8(SNES(0x11FA)) & 3;
        vehicle = v == 0 ? 0 : v == 2 ? 1 : 2;
        if (vehicle == 2) {
            wx = MEM16(SNES(0x34)) & 0xFFF;
            wy = MEM16(SNES(0x38)) & 0xFFF;
        } else {
            wx = MEM8(SNES(0xE0)) * 16;
            wy = MEM8(SNES(0xE2)) * 16;
        }
        dir = MEM8(SNES(0xF6)) & 3;
    }
    n += snprintf(o + n, cap - n, "\"wmap\":%u,\"wx\":%d,\"wy\":%d,\"wdir\":%d,\"veh\":%d,\"air\":[%u,%u],\"sw\":\"",
                  map, wx, wy, dir, vehicle, MEM8(SNES(0x1F62)), MEM8(SNES(0x1F63)));
    static const char hex[] = "0123456789abcdef";
    for (unsigned a = 0x1E40; a < 0x1F60 && n < cap - 4; a++) {
        uint8_t b = MEM8(SNES(a));
        o[n++] = hex[b >> 4];
        o[n++] = hex[b & 15];
    }
    n += snprintf(o + n, cap - n, "\",");
    return n;
}

/* A scene is running (the companion dims): on the field or the world map, the game has not passed
 * its menu check (MENU_OK_FIELD: no event, no fade, the player in control) for two seconds of
 * play. Frames come faster with the game speed, so the wait grows with it; a paused game
 * presents none, so the settings sheet never counts. Battles and menus are not scenes. */
static int scene_running(void) {
    int speed = atomic_load(&g_game_speed);
    unsigned wait = 120u * (unsigned)(speed > 1 ? speed : 1);
    return ff6_companion_party_ready() && !in_battle() && !g_menu_open && !g_continue_prompt_open &&
           g_frames + 1 - g_menu_ok_at > wait;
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
                  "\"speed\":%d,\"battleSpeed\":%d,\"gameSpeed\":%d,\"auto\":%d,\"encounters\":%d,"
                  "\"saveRequest\":%d,\"saveRevision\":%u,\"saveError\":\"%s\","
                  "\"loadRequest\":%d,\"loadError\":\"%s\",\"menu\":%d,\"scene\":%d,\"cparty\":%u,\"win\":%d,\"lang\":%d,",
                  members > 0, battle ? "battle" : map <= 1 ? "world" : "field", frame,
                  MEM16(SNES(0x82)) & 0x3FF, x, y, direction, gil, steps, seconds, g_speed,
                  atomic_load(&g_battle_speed), atomic_load(&g_game_speed), ff6_battle_auto_enabled(), g_encounters,
                  g_done_save, g_save_revision, g_save_error, g_done_load, g_load_error, g_menu_open > 0,
                  !battle && scene_running(), MEM8(SNES(CURRENT_PARTY)) & 7, window_pattern(), ff6_language());
    if (n < cap - 800) n += world_json(s + n, cap - n, map, battle);
    /* In a battle, the slot each character fights in (-1: not in this fight), from the fight's
     * own list of characters ($3ED8, two bytes a slot, actor IDs). With the party split, every
     * party has its own slots 0-3, so the party bits alone would put two characters in a slot. */
    int fight[16], fighters = 0;
    for (int i = 0; i < 16; i++) fight[i] = -1;
    for (int slot = 0; battle && slot < 4; slot++) {
        unsigned actor = MEM8(SNES(0x3ED8) + 2 * slot);
        if (actor == 0xFF || MEM16(SNES(0x3C1C) + 2 * slot) == 0xFFFF) continue;
        for (int i = 0; i < 16; i++) {
            uint32_t r = SNES(0x1600 + 37 * i);
            if (fight[i] < 0 && MEM8(r) == actor && (MEM8(SNES(0x1850 + i)) & 7) && MEM8(r + 8)) {
                fight[i] = slot;
                fighters++;
                break;
            }
        }
    }
    if (battle && !fighters)                    /* not readable: the current party's own slots */
        for (int i = 0; i < 16; i++) {
            uint8_t bits = MEM8(SNES(0x1850 + i));
            if ((bits & 7) && party_number(bits) == (MEM8(SNES(CURRENT_PARTY)) & 7u)) fight[i] = (bits >> 3) & 3;
        }
    n += snprintf(s + n, cap - n, "\"chars\":[");
    members = 0;
    for (int i = 0; i < 16 && n < cap - 512; i++) {
        uint32_t r = SNES(0x1600 + 37 * i);
        uint8_t party = MEM8(SNES(0x1850 + i)), level = MEM8(r + 8);
        if (!(party & 7) || !level || MEM8(r) == 0xFF) continue;     /* not in a party */
        int slot = (party >> 3) & 3;
        unsigned hp = MEM16(r + 9), mhp = MEM16(r + 11) & 0x3FFF, mp = MEM16(r + 13), mmp = MEM16(r + 15) & 0x3FFF;
        int fs = fight[i];
        if (fs >= 0 && MEM16(SNES(0x3C1C) + 2 * fs) != 0xFFFF) {          /* the fight's own numbers */
            hp = MEM16(SNES(0x3BF4) + 2 * fs);
            mhp = MEM16(SNES(0x3C1C) + 2 * fs);
            mp = MEM16(SNES(0x3C08) + 2 * fs);
            mmp = MEM16(SNES(0x3C30) + 2 * fs);
        }
        n += snprintf(s + n, cap - n, "%s{\"i\":%d,\"actor\":%u,\"gfx\":%u,\"name\":", members++ ? "," : "",
                      i, MEM8(r), MEM8(r + 1));
        n += json_str(s + n, cap - n, GPTR(NAMES + NAME_LEN * i), NAME_LEN);
        n += snprintf(s + n, cap - n,
                      ",\"lv\":%u,\"hp\":%u,\"mhp\":%u,\"mp\":%u,\"mmp\":%u,\"st1\":%u,\"st4\":%u,"
                      "\"party\":%u,\"slot\":%u,\"fight\":%d,\"row\":%u,\"exp\":%u,"
                      "\"stats\":[%u,%u,%u,%u],\"esper\":%u,\"gear\":[%u,%u,%u,%u,%u,%u]}",
                      level, hp, mhp, mp, mmp, MEM8(r + 20), MEM8(r + 21), party_number(party), slot, fs, (party >> 5) & 1,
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
                  "\"rages\":%d,\"dances\":%d,\"magic\":[",
                  bits(ESPERS, 4), bits(SNES(0x1CF7), 1), bits(SNES(0x1D28), 1),
                  bits(SNES(0x1D29), 3), bits(SNES(0x1D2C), 32), bits(SNES(0x1D4C), 1));
    for (int i = 0; i < MAGIC_USERS; i++) {                 /* spells each character has learned */
        int known = 0;
        for (int k = 0; k < SPELL_COUNT; k++) known += MEM8(SNES(SPELLS + 64 * i) + k) == 0xFF;
        n += snprintf(s + n, cap - n, "%s%d", i ? "," : "", known);
    }
    n += snprintf(s + n, cap - n, "]},\"foes\":[");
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

/* Speed s: every frame period divided by s, no waiting for the display above 1x, and one frame
 * in s shown (ff6_sdl_present_every: the display's refresh rate would cap the speed otherwise). */
static void apply_speed(int s, const char *why) {
    double *periods = GPTR(FRAME_PERIODS);
    if (!g_periods_saved) {                     /* as loaded, with any exe patch (60 FPS chocobo) */
        memcpy(g_periods, periods, sizeof g_periods);
        g_periods_saved = 1;
    }
    for (int i = 0; i < FRAME_MODES; i++) periods[i] = g_periods[i] / s;
    ff6_sdl_vsync(s == 1);
    ff6_sdl_present_every(s);
    ff6_pad_speed(s);                           /* the companion's presses keep up */
    g_speed = s;
    ff6_log("%s speed: %dx", why, s);
}

/* The autoload's speed-up: the logos and the title's menus behind the launcher's cover take a
 * fraction of their time (src/hle/ff6_sdl2.c). */
void ff6_companion_boost(int speed) {
    atomic_store(&g_boost, speed > 1 ? speed : 1);
}

/* The battle speed the player chose: 1x to 4x. It stays for later battles and applies only in
 * battle (ff6_companion_frame). Auto plays at 4x whatever is chosen. */
int ff6_battle_speed(void) {
    return atomic_load(&g_battle_speed);
}

/* s 1-4 sets it (the panel's Extras); 0 steps to the next, 4x back to 1x (R3, the panel's deck). */
void ff6_set_battle_speed(int s) {
    int now = atomic_load(&g_battle_speed), next = s >= 1 && s <= 4 ? s : now % 4 + 1;
    atomic_store(&g_battle_speed, next);
    if (next != now) ff6_log("battle speed: %dx chosen", next);
}

/* The game speed the player chose: 1x to 4x, on the field and the world map while the game is
 * played (ff6_companion_frame). Menus stay at 1x; battles have their own speed. */
int ff6_game_speed(void) {
    return atomic_load(&g_game_speed);
}

/* As ff6_set_battle_speed: s 1-4 sets it, 0 steps to the next. */
void ff6_set_game_speed(int s) {
    int now = atomic_load(&g_game_speed), next = s >= 1 && s <= 4 ? s : now % 4 + 1;
    atomic_store(&g_game_speed, next);
    if (next != now) ff6_log("game speed: %dx chosen", next);
}

/* The play clock ($021B-$021E: hours, minutes, seconds, frames; hours stop at 99) in frames.
 * Several routines tick it, one per scene: the field's translated SNES code (0x0098D530, through
 * the RAM accessors), a C++ helper in battles and menus (0x004762D0), and others. So it is
 * watched here, once per game frame, rather than hooked. */
static unsigned clock_frames(void) {
    return ((MEM8(SNES(0x021B)) * 60u + MEM8(SNES(0x021C))) * 60u + MEM8(SNES(0x021D))) * 60u +
           MEM8(SNES(0x021E));
}

static unsigned g_clock_at;                 /* g_frames when the clock last ran: a game is played */
static int g_clock_every = 1;               /* the speed the last frame ran at (1 while loading) */

/* At s times the speed the clock runs s times as fast: keep one tick in s, so play time, and the
 * autosave interval that reads it, stay in real time at any game or battle speed. */
static void clock_frame(void) {
    static unsigned last, carry;
    unsigned now = clock_frames(), ticks = now - last;
    if (last && now > last && ticks <= 8) {             /* ticking; a load or a reset jumps */
        g_clock_at = g_frames;
        if (g_clock_every > 1 && MEM8(SNES(0x021B)) < 99) {
            carry += ticks;
            unsigned keep = carry / (unsigned)g_clock_every;
            carry %= (unsigned)g_clock_every;
            if (keep < ticks) {
                now = last + keep;
                MEM8(SNES(0x021E)) = (uint8_t)(now % 60u);
                MEM8(SNES(0x021D)) = (uint8_t)(now / 60u % 60u);
                MEM8(SNES(0x021C)) = (uint8_t)(now / 3600u % 60u);
                MEM8(SNES(0x021B)) = (uint8_t)(now / 216000u);
            }
        } else {
            carry = 0;
        }
    }
    last = now;
}

/* A game is being played: its clock ran in the last half second of game frames (the title
 * does not run it). */
static int playing(void) {
    return g_clock_at && g_frames - g_clock_at <= 30;
}

/* Out of battle, where R3 and the panel step the game speed instead. */
int ff6_companion_playing(void) {
    return playing() && ff6_companion_party_ready();
}

static int menu_allowed(void);

/* The field can restart into a save now: see LOAD_WAIT_MS. */
static int reload_here(void) {
    return menu_allowed() && !g_menu_open && !in_battle() && !g_launch_swapped && !g_continue_prompt_open &&
           ff6_companion_party_ready();
}

/* Runs before the field loop tests its restart flag, outside its update and draw calls. */
static void field_check_restart(void) {
    g_field_check_at = g_frames + 1;
    pthread_mutex_lock(&g_lock);
    if (g_want_load && !g_active_load && reload_here()) {
        g_active_load = g_want_load;
        memcpy(g_load_slot, g_pending_slot, CONTINUE_SIZE);
        g_want_load = 0;
        MEM8(FIELD_RESTART_FLAG) = 1;
        ff6_log("companion: field reload requested");
    }
    pthread_mutex_unlock(&g_lock);
    recomp_lookup(0x00439C50u)();
}

/* After a Continue restore: the map's next scroll initialization starts at the party
 * (field_scroll_init). Not on the world maps (0-2), whose camera follows the party anyway. */
static void center_after_continue(void) {
    MEM8(SAME_MAP_RELOAD) = 0;
    g_center_field_camera = (MEM16(SAVED_MAP) & 0x1ffu) >= 3;
}

static void field_init(void) {
    if (g_active_load) {
        MEM8(LOAD_MODE) = CONTINUE_MODE;
        g_load_read = 0;
        g_center_field_camera = 0;
    }
    recomp_lookup(0x00827680u)();
    /* A Continue slot can carry the entrance scroll state. Rebuild the scroll range around
     * the restored party (the title's Continue does the same in continue_prompt). */
    if (g_active_load && g_load_read) center_after_continue();
    if (g_active_load) {
        g_done_load = g_active_load;
        g_active_load = 0;
        g_load_error = g_load_read ? "" : "restore failed";
        ff6_log("companion: field reload %s", g_load_read ? "complete" : "failed");
    }
}

/* Put the player's own quicksave back in the container's Continue slot after a launch from the
 * autosave, before anything can save. */
static void launch_restore(const char *why) {
    if (!g_launch_swapped) return;
    if (MEM32(SAVE_CONTAINER_PTR))
        memcpy(GPTR(MEM32(SAVE_CONTAINER_PTR) + CONTINUE_AT), g_launch_original, CONTINUE_SIZE);
    g_launch_swapped = g_launch_answered = 0;
    ff6_log("autosave: Continue holds the player's quicksave again (%s)", why);
}

/* FF6_CONTINUE_FILE: a Continue slot for the title's Continue to read instead of the game's. */
static void launch_slot_load(void) {
    const char *path = getenv("FF6_CONTINUE_FILE");
    if (!path || !*path) return;
    FILE *f = fopen(path, "rb");
    size_t n = f ? fread(g_launch_slot, 1, CONTINUE_SIZE, f) : 0;
    int extra = f && fgetc(f) != EOF;
    if (f) fclose(f);
    g_launch_ready = n == CONTINUE_SIZE && !extra;
    ff6_log("autosave: %s %s", g_launch_ready ? "the title's Continue will read" : "could not read", path);
}

/* The game's Continue reader copies its state synchronously. Substitute the kept state for
 * that read only, so the slot in the game's save container keeps its original contents. */
static void continue_read(void) {
    if (!g_active_load && g_launch_ready && MEM32(SAVE_CONTAINER_PTR)) {
        void *slot = GPTR(MEM32(SAVE_CONTAINER_PTR) + CONTINUE_AT);
        memcpy(g_launch_original, slot, CONTINUE_SIZE);
        memcpy(slot, g_launch_slot, CONTINUE_SIZE);
        g_launch_ready = 0;
        g_launch_swapped = 1;
        recomp_lookup(0x004E4510u)();
        ff6_log("autosave: the title's Continue reads the chosen slot (guest result 0x%08X)", g_eax);
        return;
    }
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
        /* The panel has already chosen and restored its snapshot. Yes (0) without the prompt:
         * the initializer reads the slot again (CONTINUE_READ_YES), and continue_read gives it
         * the panel's snapshot once more. Before that second read was hooked it got the
         * container's own Continue, so a reload brought back the player's quicksave instead. */
        MEM8(CONTINUE_SELECTION) = 0;
        RET(0, 0);
    }
    g_continue_prompt_open = 1;
    recomp_lookup(0x004EA2B0u)();
    g_continue_prompt_open = 0;
    /* Yes at the title's Continue, by hand or by the launcher. The title reaches the scene
     * initializer through another call than FIELD_INIT, so field_init never sees this load. The
     * slot has been read by now; the map's first scroll is still to come. */
    if (MEM8(CONTINUE_SELECTION) == 0) center_after_continue();
    if (g_launch_swapped) {
        if (MEM8(CONTINUE_SELECTION) == 0) g_launch_answered = 1;
        else launch_restore("the Continue prompt was declined");
    }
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

/* The game's menu checks passed this frame (everything but the button): see MENU_OK_FIELD. */
static void menu_ok_field(void) {
    g_menu_ok_at = g_frames + 1;
    recomp_lookup(0x005C5F10u)();
}

static void menu_ok_world(void) {
    g_menu_ok_at = g_frames + 1;
    recomp_lookup(0x005BEA80u)();
}

/* The menu was allowed this frame or the one before. */
static int menu_allowed(void) {
    return g_menu_ok_at && g_frames + 1 - g_menu_ok_at <= 2;
}

/* The commit's container write (cdecl: container, size, copy; 0 = written). An autosave keeps
 * the slot it built and skips the write. */
static void save_write(void) {
    if (g_capture_save) {
        g_capture_save = 2;
        RET(0, 0);
    }
    recomp_lookup(0x004E2E30u)();
}

void ff6_companion_install(void) {
    const char *rate = getenv("FF6_ENCOUNTERS");
    if (rate && *rate) {
        int r = atoi(rate);
        atomic_store(&g_want_encounters, r < 0 ? 0 : r > 400 ? 400 : r);
    }
    /* the launcher's Battle speed: the speed this session starts with */
    const char *speed = getenv("FF6_BATTLE_SPEED");
    if (speed && *speed) {
        int s = atoi(speed);
        if (s >= 1 && s <= 4) atomic_store(&g_battle_speed, s);
        if (s > 1) ff6_log("battle speed: %dx to start with", s);
    }
    const char *game_speed = getenv("FF6_GAME_SPEED");
    if (game_speed && *game_speed) {
        int s = atoi(game_speed);
        if (s >= 1 && s <= 4) atomic_store(&g_game_speed, s);
        if (s > 1) ff6_log("game speed: %dx to start with", s);
    }
    ff6_cheats_install();
    ff6_callsite_install(FIELD_CHECK_RESTART, field_check_restart);
    ff6_callsite_install(FIELD_INIT, field_init);
    ff6_callsite_install(CONTINUE_READ, continue_read);
    ff6_callsite_install(CONTINUE_READ_YES, continue_read);
    ff6_callsite_install(CONTINUE_PROMPT, continue_prompt);
    ff6_callsite_install(FIELD_SCROLL_INIT, field_scroll_init);
    ff6_callsite_install(MENU_SESSION, menu_session);
    ff6_callsite_install(MENU_OK_FIELD, menu_ok_field);
    ff6_callsite_install(MENU_OK_WORLD, menu_ok_world);
    ff6_callsite_install(SAVE_WRITE, save_write);
    launch_slot_load();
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

/* Where the player could save with the game's own Quicksave: see MENU_OK_FIELD. */
static int can_save_now(void) {
    return menu_allowed() && !g_menu_open && !MEM8(FIELD_RESTART_FLAG) && !g_active_load &&
           !g_launch_swapped && !g_continue_prompt_open && !in_battle() && ff6_companion_party_ready();
}

/* FF6_AUTOSAVE: minutes of play between autosaves (the launcher's 1, 5 or 10), 0 off; unset is 1.
 * The in-game settings change it while playing (ff6_autosave_minutes). */
static unsigned g_autosave_every = AUTOSAVE_INTERVAL;
static atomic_int g_autosave_minutes = -1;

static int autosave_on(void) {
    static int dir_ok = -1;
    if (dir_ok < 0) {
        const char *setting = getenv("FF6_AUTOSAVE"), *dir = getenv("FF6_STATES_DIR");
        int minutes = setting && *setting ? atoi(setting) : 1, unset = -1;
        if (minutes > 60) minutes = 60;
        if (minutes < 0) minutes = 0;
        dir_ok = dir && *dir;
        atomic_compare_exchange_strong(&g_autosave_minutes, &unset, minutes);
        if (minutes > 0 && dir_ok)
            ff6_log("autosave: on, every %d minute%s of play and when the game leaves the screen",
                    minutes, minutes == 1 ? "" : "s");
        else ff6_log("autosave: off");
    }
    int minutes = atomic_load(&g_autosave_minutes);
    if (minutes > 0) g_autosave_every = (unsigned)minutes * AUTOSAVE_INTERVAL;
    return dir_ok && minutes > 0;
}

void ff6_autosave_minutes(int minutes) {
    if (minutes < 0 || minutes > 60) return;
    atomic_store(&g_autosave_minutes, minutes);
    if (minutes) ff6_log("autosave: every %d minute%s (in-game settings)", minutes, minutes == 1 ? "" : "s");
    else ff6_log("autosave: off (in-game settings)");
}

static int autosave_ready(void) {
    return autosave_on() && can_save_now();
}

typedef struct { unsigned char slot[CONTINUE_SIZE]; unsigned seq; int notify; } autosave_job;
static pthread_mutex_t g_write_lock = PTHREAD_MUTEX_INITIALIZER;
static unsigned g_autosave_seq, g_written_seq;

/* Replace the autosave file with a finished copy, so a crash leaves the previous one. */
static int write_autosave(const autosave_job *job) {
    const char *dir = getenv("FF6_STATES_DIR");
    char path[1024], temp[1100];
    snprintf(path, sizeof path, "%s/" AUTOSAVE_FILE, dir);
    snprintf(temp, sizeof temp, "%s.tmp", path);
    pthread_mutex_lock(&g_write_lock);
    int ok = 1;
    if (job->seq > g_written_seq) {             /* a newer autosave may have been written first */
        FILE *f = fopen(temp, "wb");
        ok = f && fwrite(job->slot, 1, CONTINUE_SIZE, f) == CONTINUE_SIZE && fflush(f) == 0 &&
             fsync(fileno(f)) == 0;
        if (f && fclose(f) != 0) ok = 0;
        if (ok) ok = rename(temp, path) == 0;
        if (ok) g_written_seq = job->seq;
        else unlink(temp);
    }
    pthread_mutex_unlock(&g_write_lock);
    if (!ok) ff6_log("autosave: could not write %s", path);
    else if (job->notify) atomic_fetch_add(&g_autosaves, 1);
    return ok;
}

static void *write_autosave_thread(void *arg) {
    write_autosave(arg);
    free(arg);
    return NULL;
}

/* The game's quicksave, captured into job->slot instead of the container's Continue slot. */
static int capture_autosave(autosave_job *job) {
    uint32_t container = MEM32(SAVE_MANAGER);
    if (!container) return 0;
    static unsigned char before[CONTAINER_SIZE];
    memcpy(before, GPTR(container), CONTAINER_SIZE);
    uint32_t next_copy = MEM32(SAVE_NEXT_COPY);
    /* The game's Quicksave command copies the live play clock into saved RAM. */
    memcpy(GPTR(SNES(0x1863)), GPTR(SNES(0x021B)), 3);
    g_capture_save = 1;
    uint32_t result = hle_call_guest(QUICKSAVE, 0, NULL);
    int captured = g_capture_save == 2 && result == 0;
    g_capture_save = 0;
    if (captured) memcpy(job->slot, GPTR(container + CONTINUE_AT), CONTINUE_SIZE);
    memcpy(GPTR(container), before, CONTAINER_SIZE);
    MEM32(SAVE_NEXT_COPY) = next_copy;
    return captured;
}

/* background: write now, before Android can stop the process; otherwise write off the game
 * thread and tell the launcher's notice. */
static int autosave(unsigned seconds, const char *reason, int background) {
    g_last_autosave = seconds;
    autosave_job *job = malloc(sizeof *job);
    if (!job || !capture_autosave(job)) {
        free(job);
        ff6_log("autosave: %s save failed", reason);
        return 0;
    }
    g_background_save_pending = 0;
    job->seq = ++g_autosave_seq;
    job->notify = !background;
    ff6_log("autosave: %s (play time %u s)", reason, seconds);
    pthread_t thread;
    if (background || pthread_create(&thread, NULL, write_autosave_thread, job) != 0) {
        int saved = write_autosave(job);
        free(job);
        return saved;
    }
    pthread_detach(thread);
    return 1;
}

/* SDL delivers this on the game thread before its Android event pump suspends the game. A
 * scene, battle or menu defers the save until the player has control again. */
void ff6_autosave_background(void) {
    unsigned seconds = ff6_companion_play_seconds();
    if (!seconds || !autosave_on()) return;
    if (autosave_ready()) autosave(seconds, "background", 1);
    else if (ff6_companion_party_ready()) g_background_save_pending = 1;
}

int ff6_companion_autosaves(void) { return atomic_load(&g_autosaves); }

/* The UI can abandon a pending save after a timeout. A write already underway keeps ownership
 * of the request until it finishes, so later presses cannot replace it. */
enum { LEAVE_IDLE, LEAVE_SAVED, LEAVE_FAILED, LEAVE_PENDING, LEAVE_WRITING };
static atomic_int g_leave_state;

void ff6_leave_save(void) {
    int state = atomic_load(&g_leave_state);
    while (state != LEAVE_PENDING && state != LEAVE_WRITING &&
           !atomic_compare_exchange_weak(&g_leave_state, &state, LEAVE_PENDING)) {}
}

void ff6_cancel_leave_save(void) {
    int pending = LEAVE_PENDING;
    atomic_compare_exchange_strong(&g_leave_state, &pending, LEAVE_IDLE);
}

int ff6_leave_state(void) {
    int state = atomic_load(&g_leave_state);
    return state == LEAVE_SAVED || state == LEAVE_FAILED ? state : LEAVE_IDLE;
}

static void leave_frame(void) {
    int pending = LEAVE_PENDING;
    if (!atomic_compare_exchange_strong(&g_leave_state, &pending, LEAVE_WRITING)) return;
    unsigned seconds = ff6_companion_play_seconds();
    int saved = seconds && autosave_ready() && autosave(seconds, "leaving", 1);
    atomic_store(&g_leave_state, saved ? LEAVE_SAVED : LEAVE_FAILED);
}

static void autosave_frame(void) {
    leave_frame();
    if (!autosave_ready()) return;
    unsigned seconds = ff6_companion_play_seconds();
    if (!seconds) return;
    if (!g_last_autosave || seconds < g_last_autosave) g_last_autosave = seconds;
    if (g_background_save_pending) {
        /* A background save deferred during a battle or transition can run when it is safe. */
        g_background_save_pending = 0;
        autosave(seconds, "after resume", 0);
    } else if (seconds - g_last_autosave >= g_autosave_every) {
        autosave(seconds, "periodic", 0);
    }
}

/* Random battles at g_encounters percent of the game's. Each step raises the danger counter
 * and a battle starts when a random byte is below its high byte, so battles per step follow the
 * square root of the rise: the rise is scaled by the square of the rate (a quarter for half as
 * many battles, four times for twice as many). Fights the game starts itself are unaffected. */
int ff6_encounter_rate(void) {
    return atomic_load(&g_want_encounters);
}

static void encounters_frame(void) {
    static unsigned last, carry;
    int want = ff6_encounter_rate();
    if (want != g_encounters) {
        g_encounters = want;
        ff6_log("companion: random battles at %d%%", want);
    }
    if (in_battle()) {
        last = carry = 0;
        return;
    }
    unsigned now = MEM16(SNES(0x1F6E)), set = now;
    if (g_encounters == 0) {
        set = 0;
    } else if (g_encounters != 100 && now > last && now - last <= 0x800) {   /* steps, not a load */
        unsigned rise = (now - last) * (unsigned)(g_encounters * g_encounters) + carry;
        carry = rise % 10000;
        set = last + rise / 10000;
        if (set > 0xFFFF) set = 0xFFFF;
    }
    if (set != now) MEM16(SNES(0x1F6E)) = (uint16_t)set;
    last = set;
}

static double now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1e3 + t.tv_nsec / 1e6;
}

/* A load the field has not taken (field_check_restart): answered "restart" where the field cannot
 * reload in place (LOAD_WAIT_MS). Returns 1 when it answered. */
static int load_frame(void) {
    const char *why = NULL;
    pthread_mutex_lock(&g_lock);
    int want = g_active_load ? 0 : g_want_load;
    if (want) {
        if (g_load_seen != want) {
            g_load_seen = want;
            g_load_seen_ms = now_ms();
        }
        int field = g_field_check_at && g_frames + 1 - g_field_check_at <= 2;
        why = in_battle() ? "a battle"
            : g_menu_open ? "a menu"
            : !playing() || !ff6_companion_party_ready() ? "no game in play"
            : !field && (MEM16(SAVED_MAP) & 0x1ffu) <= 1 ? "the world map"
            : now_ms() - g_load_seen_ms >= LOAD_WAIT_MS ? (field ? "a scene" : "not the field") : NULL;
        if (why) {
            g_want_load = 0;
            g_done_load = want;
            g_load_error = "restart";
        }
    }
    pthread_mutex_unlock(&g_lock);
    if (why) ff6_log("companion: no field reload in %s: the game restarts into the save", why);
    return why != NULL;
}

/* Once per presented frame, on the game thread: the panel's settings, and a new snapshot ten
 * times a second at 60 fps. */
static atomic_int g_can_save;
int ff6_companion_can_save(void) { return atomic_load(&g_can_save); }

void ff6_companion_frame(void) {
    static unsigned frame;
    g_frames++;
    atomic_store(&g_can_save, can_save_now());  /* the in-game settings' Leave game says what it keeps */
    ff6_cheats_frame(atomic_load(&g_can_save));
    if (g_launch_answered && menu_allowed()) launch_restore("the game is loaded");
    autosave_frame();
    clock_frame();                              /* at the speed the frame ran */
    static int boosted;
    int boost = atomic_load(&g_boost);
    int battle = in_battle();
    int speed = boost > 1 ? boost
              : battle ? (ff6_battle_auto_enabled() ? 4 : atomic_load(&g_battle_speed))
              : playing() && !g_menu_open && ff6_companion_party_ready() ? atomic_load(&g_game_speed) : 1;
    if (speed != g_speed)
        apply_speed(speed, boost > 1 || boosted ? "loading" : battle ? "battle" : g_menu_open ? "menu" : "game");
    boosted = boost > 1;
    g_clock_every = boost > 1 ? 1 : speed;      /* the autoload compares the play clock as it is */
    encounters_frame();                         /* the launcher's setting, with or without the panel */
    ff6_battle_menu_frame();
    int save = atomic_load(&g_want_save);
    if (save != g_done_save) {                  /* between frames: the state is consistent */
        g_done_save = save;
        g_save_error = "";
        if (in_battle()) {
            g_save_error = "battle";
        } else if (!ff6_companion_party_ready() || !ff6_companion_play_seconds()) {
            g_save_error = "no game";
        } else if (!can_save_now()) {
            g_save_error = "busy";               /* a scene, menu or transition: as the game's own Quicksave */
        } else if (quicksave()) {
            ff6_log("companion: quicksave submitted (revision %u)", g_save_revision);
        } else {
            g_save_error = "write failed";
        }
        if (*g_save_error) ff6_log("companion: quicksave refused (%s)", g_save_error);
        build(frame);                           /* the panel learns at once */
    }
    if (load_frame()) build(frame);
    if (++frame % (6 * g_speed)) return;
    build(frame);
}

/* The panel's settings (JNI, UI thread). */
int ff6_companion_set(int what, int value) {
    if (what == FF6_PANEL_SPEED) ff6_set_battle_speed(value);
    else if (what == FF6_PANEL_GAME_SPEED) ff6_set_game_speed(value);
    else if (what == FF6_PANEL_ENCOUNTERS) atomic_store(&g_want_encounters, value < 0 ? 0 : value > 400 ? 400 : value);
    else if (what == FF6_PANEL_SAVE) return atomic_fetch_add(&g_want_save, 1) + 1;
    else if (what == FF6_PANEL_BATTLE) return ff6_battle_menu_request(value >> 16, (int)(value & 0xFFFF));
    else if (what == FF6_PANEL_AUTO) ff6_battle_auto_toggle();
    else if (what == FF6_PANEL_SOUND) return ff6_battle_sound(value);
    else if (what == FF6_PANEL_LANGUAGE) ff6_set_language(value);
    return 0;
}

/* The latest snapshot, for the UI thread (JNI). */
int ff6_companion_state(char *out, int cap) {
    pthread_mutex_lock(&g_lock);
    int n = snprintf(out, cap, "%s", g_snap);
    pthread_mutex_unlock(&g_lock);
    return n;
}
