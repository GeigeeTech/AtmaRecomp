/*
 * ff6_battle_menu.c - what the companion does in the game, rather than shows:
 *   - the touch battle menu (its Auto tab in battle): the 2015 port's own battle menu, read from
 *     its objects and driven by presses on the game's first controller (ff6_pad_press). A tap is
 *     never a command of its own: the cursor is measured after every press, as FF7Recomp's
 *     battle_menu.cpp does, so the real pad and the companion can be mixed at any point;
 *   - Auto: each turn played from the party's condition (revive, heal, else attack);
 *   - Items from the field: the game's own item use, without opening its menu;
 *   - the game's sound effects for the panel (select, item used).
 *
 * The battle menu (NOTES.md, 2026-12-02; FF6.exe SHA-1 235bc6bf...). The singleton at 0x01CA3F90
 * (made by 0x00577E30) holds the cBattleCommand at +0; each object is checked by its vtable:
 *   cBattleCommand (0x0125684C) +8   cModel@cBattleCommand (0x012568A8):
 *       +0x18/+0x1C  vector of cCharMenu* (one per party slot)
 *       +0x28        cBattleCommandActionWindow (0x01256870), shared: +0xE0 the command being
 *                    carried out, +0x248 1 while a target is chosen, +0x2E8 1 while a list is up
 *       +0x30        cCommandPallete (0x01256BB8); its +8 is the list window below
 *       +0x90        the party slot whose turn it is
 *   cCharMenu (0x012568D4) +8        cModel@cCharMenu (0x01256988):
 *       +0x0C slot, +0x10 character (actor ID), +0x328 3 on its command list;
 *       +0x32C/+0x330 vector of cCommandButton* (0x01256C60; its model at +8, 0x01256D2C, has
 *       the SNES command ID at +0x1C, 0xFF for an empty place; while a target is chosen the front
 *       places hold the targets' IDs instead); +0x33C the cursor of both lists
 *   cUiFlbBattleCommonWindowList (0x01259270): +0x154 entries (-1 closed), +0x1A0 its cursor,
 *       +0x160 (16 bits) the item just picked from it
 * Battle items are listed in inventory order (0x014927CC IDs, 0x014928EC counts, 288 places);
 * a battle keeps its own count and settles the inventory afterwards.
 * FF6_BATTLE_MENU=0 turns all of this off.
 */
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "recomp_types.h"
#include "ff6_boot.h"
#include "ff6_hle.h"
#include "guest_alloc.h"

#define BATTLE_UI 0x01CA3F90u
#define VT_BATTLE_COMMAND 0x0125684Cu
#define VT_BATTLE_MODEL 0x012568A8u
#define VT_CHAR_MENU 0x012568D4u
#define VT_CHAR_MODEL 0x01256988u
#define VT_COMMAND_BUTTON 0x01256C60u
#define VT_BUTTON_MODEL 0x01256D2Cu
#define VT_PALETTE 0x01256BB8u
#define VT_WINDOW_LIST 0x01259270u
#define VT_ACTION_WINDOW 0x01256870u
#define ITEM_IDS 0x014927CCu
#define ITEM_COUNTS 0x014928ECu
#define ITEM_SLOTS 0x120
#define SNES(a) (0x0145ADBCu + ((uint32_t)(a) - 0x1600u))     /* the SNES RAM block (ff6_companion.c) */
#define CMD_ITEMS 0x01

enum { MODE_COMMANDS = 3, MODE_LIST = 1, MODE_TARGETS = 5 };
/* SDL_GameControllerButton */
enum { BTN_A = 0, BTN_B = 1, BTN_UP = 11, BTN_DOWN = 12, BTN_LEFT = 13, BTN_RIGHT = 14 };

typedef struct {
    int slot, character, mode, cursor, raw_mode, in_list, in_targets;
    int commands, command[16];             /* by cursor index: command IDs (or the targets), 0xFF empty */
    int list, list_cursor, picked;         /* list window: entries (-1 closed), cursor, item */
    int chosen;                            /* the command being carried out, 0xFF none */
} bm_view;

static int heap(uint32_t p, uint32_t size) {
    static uint32_t lo, hi;
    if (!hi) guest_alloc_arena(&lo, &hi);
    return p >= lo && p + size <= hi && !(p & 3);
}

static uint32_t object(uint32_t p, uint32_t vtable) {
    return heap(p, 0x800) && MEM32(p) == vtable ? p : 0;
}

/* The party slot's menu model, or 0. */
static uint32_t char_model(uint32_t btl, int slot) {
    uint32_t begin = MEM32(btl + 0x18), end = MEM32(btl + 0x1C);
    if (!heap(begin, 16) || end < begin || (end - begin) / 4 > 4 || slot < 0 || (uint32_t)slot >= (end - begin) / 4) return 0;
    uint32_t menu = object(MEM32(begin + 4 * slot), VT_CHAR_MENU);
    return menu ? object(MEM32(menu + 8), VT_CHAR_MODEL) : 0;
}

static uint32_t window_list(uint32_t btl) {
    uint32_t palette = object(MEM32(btl + 0x30), VT_PALETTE);
    return palette ? object(MEM32(palette + 8), VT_WINDOW_LIST) : 0;
}

/* The battle menu as it is now. 0: no battle menu (or not one this code knows). */
static int bm_read(bm_view *v) {
    memset(v, 0, sizeof *v);
    v->slot = v->list = -1;
    uint32_t root = MEM32(BATTLE_UI);
    if (!heap(root, 0x28)) return 0;
    uint32_t cmd = object(MEM32(root), VT_BATTLE_COMMAND);
    uint32_t btl = cmd ? object(MEM32(cmd + 8), VT_BATTLE_MODEL) : 0;
    if (!btl) return 0;
    int slot = (int)MEM32(btl + 0x90);
    uint32_t model = char_model(btl, slot);
    if (!model) return 1;                                           /* nobody's turn */
    v->slot = slot;
    v->character = (int)MEM32(model + 0x10);
    v->raw_mode = (int)MEM32(model + 0x328);
    v->cursor = (int)MEM32(model + 0x33C);
    uint32_t begin = MEM32(model + 0x32C), end = MEM32(model + 0x330);
    if (heap(begin, 4) && end >= begin && (end - begin) / 4 <= 16) {
        v->commands = (int)((end - begin) / 4);
        for (int i = 0; i < v->commands; i++) {
            uint32_t button = object(MEM32(begin + 4 * i), VT_COMMAND_BUTTON);
            uint32_t bm = button ? object(MEM32(button + 8), VT_BUTTON_MODEL) : 0;
            v->command[i] = bm ? (int)(MEM32(bm + 0x1C) & 0xFF) : 0xFF;
        }
    }
    uint32_t win = window_list(btl);
    if (win) {
        v->list = (int)MEM32(win + 0x154);
        v->list_cursor = (int)MEM32(win + 0x1A0);
        v->picked = MEM16(win + 0x160);
    }
    uint32_t action = object(MEM32(btl + 0x28), VT_ACTION_WINDOW);
    v->chosen = action ? (int)(MEM32(action + 0xE0) & 0xFF) : 0xFF;
    /* The action window is shared: +0x248 is 1 while a target is chosen, +0x2E8 while a list
     * window is up. The character's own +0x328 is 3 on its command list. */
    v->in_targets = action ? MEM8(action + 0x248) : 0;
    v->in_list = action ? MEM8(action + 0x2E8) : 0;
    v->mode = v->in_targets ? MODE_TARGETS : v->in_list && v->list >= 0 ? MODE_LIST
            : v->raw_mode == MODE_COMMANDS ? MODE_COMMANDS : 0;
    return 1;
}

/* ---- actions: requested on the UI thread, carried out on the game thread ------------------- */

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static int g_next, g_want_op, g_want_arg, g_want_id;               /* g_lock */
static int g_done;                                                  /* the last finished request */
static char g_note[96];

static struct {
    int id, op, arg, stage, tries, wait, cols, last, last_button, target;
    unsigned frames;
} act;

static atomic_int g_auto;
static int g_auto_failures;

static void finish(const char *note) {
    if (*note) ff6_log("battle menu: %s", note);
    if (act.id < 0) {                                               /* Auto's own turn */
        g_auto_failures = *note ? g_auto_failures + 1 : 0;
        if (g_auto_failures >= 3) { atomic_store(&g_auto, 0); ff6_log("battle menu: auto off after 3 failed turns"); }
    } else {
        char copy[sizeof g_note];
        snprintf(copy, sizeof copy, "%s", note);                    /* note may be g_note itself */
        pthread_mutex_lock(&g_lock);
        g_done = act.id;
        snprintf(g_note, sizeof g_note, "%s", copy);
        pthread_mutex_unlock(&g_lock);
    }
    memset(&act, 0, sizeof act);
}

static void press(int button, int wait) {
    ff6_pad_press(button);
    act.last_button = button;
    act.wait = wait;
}

/* Move a one-dimensional cursor (the command or target list) one step toward `target`. */
static int step_line(int cursor, int target) {
    if (cursor == target) return 0;
    if (++act.tries > 32) return -1;
    press(target > cursor ? BTN_DOWN : BTN_UP, 3);
    return 1;
}

/* Move the list window's cursor one step toward `target`: Left/Right within a row, Up/Down
 * across rows. The row length is learned from the first Up/Down that moved. */
static int step_grid(int cursor, int target) {
    if (act.last_button == BTN_DOWN || act.last_button == BTN_UP) {
        int moved = cursor - act.last;
        if (moved < 0) moved = -moved;
        if (moved > 0 && moved < 16) act.cols = moved;
    }
    act.last = cursor;
    if (cursor == target) return 0;
    if (++act.tries > 160) return -1;
    int cols = act.cols ? act.cols : 2;
    int distance = target - cursor;
    if (distance >= cols) press(BTN_DOWN, 3);
    else if (-distance >= cols) press(BTN_UP, 3);
    else press(distance > 0 ? BTN_RIGHT : BTN_LEFT, 3);
    return 1;
}

/* Where an inventory item sits in the battle Item list, which shows the inventory's items in
 * order: either all of them or only those used from a battle (the consumables, 0xE7-0xFE).
 * The list's own count tells which; -1 if neither fits. */
static int item_index(int id, int entries) {
    int all = 0, usable = 0, at_all = -1, at_usable = -1;
    for (int slot = 0; slot < ITEM_SLOTS; slot++) {
        unsigned count = MEM8(ITEM_COUNTS + slot);
        unsigned item = MEM8(ITEM_IDS + slot) | ((count & 0x80) << 1);
        if (!(count & 0x7F) || item == 0xFF || item == 0x1FF) continue;
        if ((int)item == id) { at_all = all; if (item >= 0xE7 && item <= 0xFE) at_usable = usable; }
        all++;
        if (item >= 0xE7 && item <= 0xFE) usable++;
    }
    if (entries == all) return at_all;
    if (entries == usable) return at_usable;
    ff6_log("battle menu: item list of %d entries, inventory %d (%d used in battles)", entries, all, usable);
    return -1;
}

static int command_index(const bm_view *v, int id) {
    for (int i = 0; i < v->commands; i++) if (v->command[i] == id) return i;
    return -1;
}

/* Back out to the command list (B) while the turn is still this one. */
static int to_commands(const bm_view *v) {
    if (v->mode == MODE_COMMANDS) return 0;
    if (v->mode == MODE_LIST || v->mode == MODE_TARGETS) {
        if (++act.tries > 6) return -1;
        press(BTN_B, 8);
        return 1;
    }
    return 2;                                                       /* not this one's turn (yet) */
}

static void run_field_item(void);
static void run_auto(const bm_view *v);

static void run(void) {
    if (!act.id) {
        pthread_mutex_lock(&g_lock);
        if (g_want_id) {
            act.id = g_want_id; act.op = g_want_op; act.arg = g_want_arg;
            g_want_id = 0;
        }
        pthread_mutex_unlock(&g_lock);
        if (!act.id) return;
        act.last = -1;
    }
    if (++act.frames > 60 * 8) { finish("The battle menu did not respond"); return; }
    if (!ff6_pad_idle()) return;
    if (act.wait > 0) { act.wait--; return; }
    if (act.op == FF6_BATTLE_PAD) {                                /* one button, in or out of a menu */
        press(act.arg, 2);
        finish("");
        return;
    }
    if (act.op == FF6_FIELD_ITEM) { run_field_item(); return; }
    bm_view v;
    if (!bm_read(&v)) { finish(act.op == FF6_BATTLE_AUTO ? "" : "Not in a battle"); return; }
    if (v.slot < 0) {                                              /* wait for a turn */
        if (act.op == FF6_BATTLE_AUTO || act.frames > 60 * 3) finish(act.op == FF6_BATTLE_AUTO ? "" : "Wait for a character's turn");
        return;
    }
    if (act.op == FF6_BATTLE_AUTO) { run_auto(&v); return; }
    int r;
    switch (act.op) {
    case FF6_BATTLE_COMMAND:                                       /* cursor index in the commands */
        if (act.stage == 0) {
            r = to_commands(&v);
            if (r == 1) return;
            if (r == 2) { if (act.frames > 60 * 3) finish("Wait for a character's turn"); return; }
            if (r < 0) { finish("Could not reach the command list"); return; }
            if (act.arg < 0 || act.arg >= v.commands || v.command[act.arg] == 0xFF) { finish("That command is not there"); return; }
            act.stage = 1;
            act.tries = 0;
        }
        r = step_line(v.cursor, act.arg);
        if (r < 0) { finish("Could not reach that command"); return; }
        if (r == 0) { press(BTN_A, 6); finish(""); }
        return;
    case FF6_BATTLE_ITEM:                                          /* an item ID: Items, then the item */
        if (act.stage == 0) {                                       /* the command list */
            if (v.mode == MODE_LIST && v.chosen == CMD_ITEMS && v.list >= 0) { act.stage = 2; act.tries = 0; return; }
            r = to_commands(&v);
            if (r == 1) return;
            if (r == 2) { if (act.frames > 60 * 3) finish("Wait for a character's turn"); return; }
            if (r < 0) { finish("Could not reach the command list"); return; }
            act.target = command_index(&v, CMD_ITEMS);
            if (act.target < 0) { finish("This character has no Items command"); return; }
            act.stage = 1;
            act.tries = 0;
        }
        if (act.stage == 1) {                                       /* Items */
            if (v.mode != MODE_COMMANDS) { act.stage = 0; return; }
            r = step_line(v.cursor, act.target);
            if (r < 0) { finish("Could not reach Items"); return; }
            if (r == 0) { press(BTN_A, 8); act.stage = 2; act.tries = 0; }
            return;
        }
        if (act.stage == 2) {                                       /* the list opened */
            if (v.mode != MODE_LIST || v.list < 0) {
                if (++act.tries > 60) finish("The item list did not open");
                return;
            }
            act.target = item_index(act.arg, v.list);
            if (act.target < 0 || act.target >= v.list) { finish("Pick it from the item list"); return; }
            act.stage = 3;
            act.tries = 0;
            act.cols = 0;
            act.last = -1;
            act.last_button = -1;
            act.frames = 0;                                         /* long lists take a while */
            return;
        }
        if (act.stage == 3) {                                       /* walk the list to it */
            if (v.mode != MODE_LIST || v.list < 0) { finish("The item list closed"); return; }
            r = step_grid(v.list_cursor, act.target);
            if (r < 0) { finish("Could not reach that item"); return; }
            if (r == 0) { press(BTN_A, 8); act.stage = 4; act.tries = 0; }
            return;
        }
        if (act.stage == 4) {                                       /* the game took that item */
            if (v.mode != MODE_TARGETS) {
                if (++act.tries > 60) finish("The item could not be used now");
                return;
            }
            if (v.picked != act.arg) { press(BTN_B, 8); finish("That was another item; pick it from the list"); return; }
            finish("Choose who gets it");
        }
        return;
    case FF6_BATTLE_LIST:                                          /* an entry of the open list */
        if (v.mode != MODE_LIST || v.list < 0) { finish("No list is open"); return; }
        if (act.arg < 0 || act.arg >= v.list) { finish("That entry is not there"); return; }
        r = step_grid(v.list_cursor, act.arg);
        if (r < 0) { finish("Could not reach that entry"); return; }
        if (r == 0) { press(BTN_A, 6); finish(""); }
        return;
    case FF6_BATTLE_TARGET:                                        /* a place in the target list */
        if (v.mode != MODE_TARGETS) { finish("Not choosing a target"); return; }
        r = step_line(v.cursor, act.arg);
        if (r < 0) { finish("Could not reach that target"); return; }
        if (r == 0) { press(BTN_A, 6); finish(""); }
        return;
    }
    finish("Unknown request");
}

/* ---- Items from the field: the game's own item use, without its menu ---------------------
 * The Items menu's "use on this party member" (0x00485790) asks 0x004874C0 to use the item in an
 * inventory place on the member in a battle slot: it checks the item would do something (HP or
 * MP not full, a status to cure, Phoenix Down on a fallen member...) and, if so, has the game
 * apply it (0x004760C0, the item's own effect code). It returns 1 when the item would do
 * nothing; otherwise the menu takes one from that place (0x00476C10). 0x004874C0 reads only
 * two fields of the menu: +0x6042 the battle slot and +0x6054 the party table (the singleton
 * 0x00476040 returns), so a small stand-in carries them here. Called between frames on the game
 * thread, outside battles and menus (ff6_companion_menu_open). */
#define PARTY_TABLE_GET 0x00476040u
#define ITEM_TRY_USE 0x004874C0u          /* thiscall (menu), arg: pointer to the inventory place (u16) */
#define ITEM_SET_COUNT 0x00476C10u        /* thiscall (pointer to the inventory place), arg: count */
#define ITEM_CLEAR_PLACE 0x004761B0u      /* (place): empty it */
#define MENU_SLOT 0x6042u
#define MENU_PARTY 0x6054u
#define MENU_PLACE 0x6040u

static int item_place(int id) {
    for (int slot = 0; slot < ITEM_SLOTS; slot++) {
        unsigned count = MEM8(ITEM_COUNTS + slot);
        unsigned item = MEM8(ITEM_IDS + slot) | ((count & 0x80) << 1);
        if ((int)item == id && (count & 0x7F)) return slot;
    }
    return -1;
}

static int item_count(int id) {
    int place = item_place(id);
    return place < 0 ? 0 : MEM8(ITEM_COUNTS + place) & 0x7F;
}

/* The game's sound effects (0x004E0EF0, cdecl(id)): 0x164 its menus' select, 0x152 an item used
 * (both as the Items menus play them, 0x0048E344 and 0x0048E376). */
#define SOUND_PLAY 0x004E0EF0u
#define SOUND_ITEM_USED 0x152u
static atomic_int g_sound;

static void play_sound(uint32_t id) {
    hle_call_guest(SOUND_PLAY, 1, &id);
}

int ff6_battle_sound(int id) {
    atomic_store(&g_sound, id);
    return 0;
}

/* FF6_FIELD_ITEM: arg = item ID | battle slot << 12. */
static void run_field_item(void) {
    static unsigned char *menu;                                     /* the stand-in, in guest memory */
    int id = act.arg & 0xFFF, slot = (act.arg >> 12) & 3;
    if (act.stage == 0) {                                           /* the panel's select sound first */
        act.stage = 1;
        act.wait = 15;
        return;
    }
    if (ff6_companion_in_battle()) { finish("Use it from the battle menu"); return; }
    if (ff6_companion_menu_open()) { finish("Close the game's menu first"); return; }
    int place = item_place(id);
    if (place < 0) { finish("None left"); return; }
    if (!menu && !(menu = guest_malloc(0x6100))) { finish("Out of memory"); return; }
    memset(menu, 0, 0x6100);
    uint32_t m = GVA(menu);
    uint32_t party = hle_call_guest(PARTY_TABLE_GET, 0, NULL);
    if (!heap(party, 4)) { finish("The party is not ready"); return; }
    MEM8(m + MENU_SLOT) = (uint8_t)slot;
    MEM32(m + MENU_PARTY) = party;
    MEM16(m + MENU_PLACE) = (uint16_t)place;
    uint32_t arg = m + MENU_PLACE;
    /* The item's effect runs the battle engine's translated code, which works in the same SNES
     * RAM the field engine is using mid-frame (the menu, where it normally runs, rebuilds the
     * field afterwards). Keep only what the item changed: the characters ($1600-$184F). */
    static uint8_t ram_before[0x20000];
    uint8_t *ram = GPTR(SNES(0x0000));                              /* $7E0000-$7FFFFF */
    memcpy(ram_before, ram, sizeof ram_before);
    g_ecx = m;
    int result = (int)(hle_call_guest(ITEM_TRY_USE, 1, &arg) & 0xFF);
    memcpy(ram, ram_before, 0x1600);
    memcpy(ram + 0x1850, ram_before + 0x1850, sizeof ram_before - 0x1850);
    if (result == 1) { finish("It would have no effect"); return; }
    int left = (MEM8(ITEM_COUNTS + place) & 0x7F) - 1;             /* as the menu does: one used */
    uint32_t count = (uint32_t)(left > 0 ? left : 0);
    g_ecx = arg;
    hle_call_guest(ITEM_SET_COUNT, 1, &count);
    if (left <= 0) {
        uint32_t p = (uint32_t)place;
        hle_call_guest(ITEM_CLEAR_PLACE, 1, &p);
    }
    play_sound(SOUND_ITEM_USED);
    ff6_log("companion: used item %d on battle slot %d (%d left)", id, slot, left > 0 ? left : 0);
    finish("Used");
}

/* ---- Auto: each turn played from the party's condition --------------------------------------
 * The plan, in order: a fallen ally and a Phoenix Down: revive; an ally under 40% HP: the
 * smallest healing item that covers what is missing (or, with Magitek and no item, Healing
 * Force, the fourth beam of a four-beam Magitek list); otherwise Attack (Magitek's first beam
 * when there is no Attack), else Defend. The enemy is not considered; a default target is
 * taken. Party numbers come from the battle RAM ($3BF4 HP, $3C1C max HP by battle slot). */
#define CMD_ATTACK 0x00
#define CMD_DEFEND 0x15
#define CMD_MAGITEK 0x1D
#define ITEM_PHOENIX_DOWN 0xF0

static int g_auto_wait, g_auto_no_items, g_auto_stuck;
static uint8_t g_auto_used[0x200];               /* items Auto used this battle (the battle keeps its own count) */

static struct { int command, item, target, magitek_heal; } plan;

static int has_item(int id) { return id >= 0 && id < 0x200 && item_count(id) > g_auto_used[id]; }

/* The healing item to use for `missing` HP: the smallest that covers it, else the largest held. */
static int heal_item(int missing) {
    static const int ids[] = {0xE8, 0xE9, 0xEA, 0xEE};          /* Potion 50, Hi-Potion 250, X-Potion, Elixir */
    static const int heals[] = {50, 250, 9999, 9999};
    int best = -1;
    for (int i = 0; i < 4; i++) {
        if (!has_item(ids[i])) continue;
        if (heals[i] >= missing) return ids[i];
        best = ids[i];
    }
    return best;
}

/* Attack (Magitek's first beam when there is no Attack), else Defend, else any command. */
static void plan_attack(const bm_view *v) {
    plan.item = plan.target = -1;
    plan.magitek_heal = 0;
    plan.command = command_index(v, CMD_ATTACK);
    if (plan.command < 0) plan.command = command_index(v, CMD_MAGITEK);
    if (plan.command < 0) plan.command = command_index(v, CMD_DEFEND);
    for (int i = 0; plan.command < 0 && i < v->commands; i++) if (v->command[i] != 0xFF) plan.command = i;
}

static int auto_plan(const bm_view *v) {
    memset(&plan, 0, sizeof plan);
    plan.item = plan.target = -1;
    int place = 0, fallen = -1, low = -1, low_pct = 101, low_missing = 0;
    for (int slot = 0; slot < 4; slot++) {
        unsigned mhp = MEM16(SNES(0x3C1C) + 2 * slot), hp = MEM16(SNES(0x3BF4) + 2 * slot);
        if (mhp == 0xFFFF || mhp == 0) continue;                   /* nobody there */
        if (hp == 0 && fallen < 0) fallen = place;
        int pct = (int)(hp * 100 / mhp);
        if (hp > 0 && pct < 40 && pct < low_pct) { low = place; low_pct = pct; low_missing = (int)(mhp - hp); }
        place++;
    }
    int items = g_auto_no_items ? -1 : command_index(v, CMD_ITEMS);
    if (items >= 0 && fallen >= 0 && has_item(ITEM_PHOENIX_DOWN)) {
        plan.command = items; plan.item = ITEM_PHOENIX_DOWN; plan.target = fallen;
        return 1;
    }
    if (low >= 0) {
        int item = items >= 0 ? heal_item(low_missing) : -1;
        if (item >= 0) { plan.command = items; plan.item = item; plan.target = low; return 1; }
        int magitek = command_index(v, CMD_MAGITEK);
        if (magitek >= 0) { plan.command = magitek; plan.magitek_heal = 1; return 1; }
    }
    plan_attack(v);
    return plan.command >= 0;
}

/* An item could not be used: no more items this battle; back out and attack this turn. */
static void auto_item_failed(const bm_view *v, const char *why) {
    ff6_log("battle menu: auto: %s (item %d, list of %d)", why, plan.item, v->list);
    g_auto_no_items = 1;
    press(BTN_B, 10);
    plan_attack(v);
    if (plan.command < 0) { finish("Auto: no command to fall back on"); return; }
    act.stage = 0;
    act.tries = 0;
}

/* FF6_BATTLE_AUTO: the plan above, one turn. */
static void run_auto(const bm_view *v) {
    int r;
    switch (act.stage) {
    case 0:                                                         /* the command (after any Back) */
        if (v->mode == MODE_LIST || v->mode == MODE_TARGETS) {
            if (++act.tries % 12 == 0) press(BTN_B, 10);
            if (act.tries > 60) finish("");
            return;
        }
        if (v->mode != MODE_COMMANDS) { if (++act.tries > 40) finish(""); return; }
        r = step_line(v->cursor, plan.command);
        if (r < 0) { finish("Auto: could not reach the command"); return; }
        if (r == 0) { press(BTN_A, 8); act.stage = 1; act.tries = 0; act.last = v->slot; }
        return;
    case 1:                                                         /* what it opened */
        if (v->mode == MODE_LIST) {
            act.stage = 2; act.tries = 0; act.cols = 0; act.last = -1; act.last_button = -1;
            act.target = plan.item >= 0 ? item_index(plan.item, v->list) : plan.magitek_heal && v->list == 4 ? 3 : 0;
            if (act.target < 0) auto_item_failed(v, "item not placed in the list");
            return;
        }
        if (v->mode == MODE_TARGETS) { act.stage = 4; act.tries = 0; return; }
        if (++act.tries > 40) finish("");                           /* done without a choice (Defend) */
        return;
    case 2:                                                         /* the list entry */
        if (v->mode != MODE_LIST) { finish(""); return; }
        r = step_grid(v->list_cursor, act.target);
        if (r < 0) { if (plan.item >= 0) auto_item_failed(v, "could not reach the item"); else { press(BTN_B, 8); finish(""); } return; }
        if (r == 0) { press(BTN_A, 8); act.stage = 3; act.tries = 0; }
        return;
    case 3:                                                         /* the entry was taken */
        if (v->mode == MODE_TARGETS) {
            if (plan.item >= 0 && v->picked != plan.item) { press(BTN_B, 8); auto_item_failed(v, "another item was picked"); return; }
            act.stage = 4; act.tries = 0;
            return;
        }
        if (++act.tries > 40) { if (plan.item >= 0) auto_item_failed(v, "the item was not taken"); else { press(BTN_B, 8); finish(""); } }
        return;
    case 4:                                                         /* the target */
        if (v->mode != MODE_TARGETS) { finish(""); return; }
        if (plan.target >= 0) {
            r = step_line(v->cursor, plan.target);
            if (r < 0) { press(BTN_A, 8); act.stage = 5; return; }
            if (r > 0) return;
        }
        press(BTN_A, 8);
        if (plan.item >= 0 && plan.item < 0x200) g_auto_used[plan.item]++;
        act.stage = 5;
        act.tries = 0;
        return;
    case 5:
        if (v->mode != MODE_TARGETS || ++act.tries > 40) finish("");
        return;
    }
}

static void auto_turn(void) {
    if (!atomic_load(&g_auto) || act.id) { g_auto_wait = g_auto_stuck = 0; return; }
    if (!ff6_companion_in_battle()) {                               /* a new battle: items again */
        g_auto_no_items = 0;
        memset(g_auto_used, 0, sizeof g_auto_used);
    }
    pthread_mutex_lock(&g_lock);
    int pending = g_want_id;
    pthread_mutex_unlock(&g_lock);
    bm_view v;
    if (pending || !bm_read(&v) || v.slot < 0 || !ff6_pad_idle()) { g_auto_wait = g_auto_stuck = 0; return; }
    if (v.mode == MODE_LIST || v.mode == MODE_TARGETS) {            /* left in a window: back out */
        if (++g_auto_stuck >= 90) { g_auto_stuck = 0; ff6_pad_press(BTN_B); }
        g_auto_wait = 0;
        return;
    }
    g_auto_stuck = 0;
    if (v.mode != MODE_COMMANDS) { g_auto_wait = 0; return; }
    if (++g_auto_wait < 15) return;                                /* the turn's menu settles */
    g_auto_wait = 0;
    if (!auto_plan(&v)) return;
    act.id = -1;                                                    /* not a panel request */
    act.op = FF6_BATTLE_AUTO;
    act.last = -1;
}

int ff6_battle_auto(int on) {
    atomic_store(&g_auto, on != 0);
    g_auto_failures = 0;
    ff6_log("battle menu: auto %s", on ? "on" : "off");
    return 0;
}

/* Game thread, once per frame. */
void ff6_battle_menu_frame(void) {
    static int off = -1;
    if (off < 0) { const char *e = getenv("FF6_BATTLE_MENU"); off = e && !strcmp(e, "0"); }
    if (off) return;
    int sound = atomic_exchange(&g_sound, 0);
    if (sound > 0 && sound < 0x1000) play_sound((uint32_t)sound);
    auto_turn();
    run();
}

/* UI thread: queue a request (FF6_BATTLE_*); a new one replaces one not started. */
int ff6_battle_menu_request(int op, int arg) {
    pthread_mutex_lock(&g_lock);
    int id = ++g_next;
    g_want_op = op;
    g_want_arg = arg;
    g_want_id = id;
    pthread_mutex_unlock(&g_lock);
    return id;
}

/* Game thread: the menu for the snapshot, as `,"bm":{...}` (or null), and the last result. */
int ff6_battle_menu_json(char *s, int cap) {
    bm_view v;
    int n = 0;
    pthread_mutex_lock(&g_lock);
    int done = g_done, pending = g_want_id;
    char note[sizeof g_note];
    snprintf(note, sizeof note, "%s", g_note);
    pthread_mutex_unlock(&g_lock);
    n += snprintf(s + n, cap - n, ",\"bmDone\":%d,\"bmBusy\":%d,\"bmNote\":\"%s\",\"auto\":%d", done,
                  act.id > 0 || pending ? 1 : 0, note, atomic_load(&g_auto));
    if (!bm_read(&v)) return n + snprintf(s + n, cap - n, ",\"bm\":null");
    n += snprintf(s + n, cap - n, ",\"bm\":{\"slot\":%d,\"char\":%d,\"mode\":%d,\"cur\":%d,"
                  "\"list\":%d,\"lcur\":%d,\"chosen\":%d,\"cmds\":[", v.slot, v.character, v.mode, v.cursor,
                  v.list, v.list_cursor, v.chosen);
    for (int i = 0; i < v.commands && n < cap - 8; i++) n += snprintf(s + n, cap - n, "%s%d", i ? "," : "", v.command[i]);
    /* each party slot's character (the target list names allies by these IDs) */
    n += snprintf(s + n, cap - n, "],\"party\":[");
    uint32_t root = MEM32(BATTLE_UI), cmd = heap(root, 0x28) ? object(MEM32(root), VT_BATTLE_COMMAND) : 0;
    uint32_t btl = cmd ? object(MEM32(cmd + 8), VT_BATTLE_MODEL) : 0;
    for (int i = 0; i < 4 && n < cap - 8; i++) {
        uint32_t model = btl ? char_model(btl, i) : 0;
        n += snprintf(s + n, cap - n, "%s%u", i ? "," : "", model ? MEM32(model + 0x10) & 0xFF : 0xFF);
    }
    return n + snprintf(s + n, cap - n, "]}");
}
