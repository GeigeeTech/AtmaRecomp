/* The pinned 2015 game's victory routine. Use the game's own level-up, reward message,
 * inventory and save paths. Never infer rewards from changes to the player's balance. */
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include "recomp_types.h"
#include "ff6_boot.h"
#include "ff6_mods.h"
#include "ff6_cheats.h"

#define RAM(a) (0x014597BCu + (a))
#define READ_BYTE 0x00439C50u
#define DROP_TABLE 0x0871BB9Eu
#define ITEM_ARG 0x01CAF6E4u

typedef struct {
    int gil, exp, guarantee, item, count;
    int stats[CHEAT_ACTORS][CHEAT_STATS];
    unsigned actors;
} Cheats;

static Cheats active, pending;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static atomic_int changed;

void ff6_cheats_set(const int v[CHEAT_WORDS]) {
    Cheats c = {0};
    if (v[0] == 1) {
        /* Multipliers in half units. Zero means leave the original calculation alone. */
        if (v[1] == 1 || v[1] == 4 || v[1] == 10 || v[1] == 20 || v[1] == 200) c.gil = v[1];
        if (v[2] == 1 || v[2] == 4 || v[2] == 6 || v[2] == 8) c.exp = v[2];
        c.guarantee = v[3] == 1;
        if (v[4] >= 0 && v[4] < 271 && v[4] != 255 && v[5] >= 1 && v[5] <= 99) {
            c.item = v[4];
            c.count = v[5];
        }
        const int max[] = {128, 128, 128, 128, 9999, 999};
        for (int i = 0; i < CHEAT_ACTORS; i++) {
            for (int s = 0; s < CHEAT_STATS; s++) {
                int n = v[6 + i * CHEAT_STATS + s];
                if (n > 0 && n <= max[s]) {
                    c.stats[i][s] = n;
                    c.actors |= 1u << i;
                }
            }
        }
    }
    pthread_mutex_lock(&lock);
    pending = c;
    atomic_store(&changed, 1);
    pthread_mutex_unlock(&lock);
}

/* Only the game thread touches active or guest memory. Skip temporary substitutes, empty
 * slots and scene transitions. Preserve the two HP/MP growth flags and never revive a KO. */
void ff6_cheats_frame(int safe) {
    if (atomic_load(&changed)) {
        pthread_mutex_lock(&lock);
        active = pending;
        atomic_store(&changed, 0);
        pthread_mutex_unlock(&lock);
    }
    if (!safe || !active.actors) return;
    for (int i = 0; i < CHEAT_ACTORS; i++) {
        if (!(active.actors & (1u << i))) continue;
        uint32_t r = RAM(0x1600 + 37 * i);
        if (MEM8(r) != i || !(MEM8(RAM(0x1850 + i)) & 7) || !MEM8(r + 8)) continue;
        const int *stats = active.stats[i];
        for (int s = 0; s < 4; s++)
            if (stats[s] && MEM8(r + 26 + s) != stats[s]) MEM8(r + 26 + s) = stats[s];
        for (int s = 0; s < 2; s++) {
            uint32_t addr = r + 11 + 4 * s;
            int n = stats[4 + s];
            if (!n || (MEM16(addr) & 0x3fff) == n) continue;
            MEM16(addr) = (MEM16(addr) & 0xc000) | n;
            if (MEM16(addr - 2) > n) MEM16(addr - 2) = n;
        }
    }
}

static void scale(uint32_t addr, unsigned factor) {
    uint32_t base = MEM16(addr) | ((uint32_t)MEM8(addr + 2) << 16);
    uint32_t value = base * factor / 2;
    if (value > 9999999) value = 9999999;
    MEM16(addr) = value;
    MEM8(addr + 2) = value >> 16;
    ff6_log("cheats: %s %u -> %u", addr == RAM(0x2f35) ? "EXP" : "gil", base, value);
}

/* First byte reads after party division (EXP) and relic bonuses (gil). */
static void experience(void) {
    if (active.exp) scale(RAM(0x2f35), active.exp);
    recomp_lookup(READ_BYTE)();
}

static void gil(void) {
    if (active.gil) scale(RAM(0x2f3e), active.gil);
    recomp_lookup(READ_BYTE)();
}

/* Each monster has two steal bytes followed by two drop bytes. The routine at AE095B
 * reads one rolled drop, then ignores the high byte of its translated word load.
 * Keep the game's successful roll. If that slot is empty, try the other drop only. */
static void drop(void) {
    uint32_t addr = MEM32(g_esp + 4);
    recomp_lookup(READ_BYTE)();
    if (!active.guarantee && !active.count) return;
    unsigned item = g_eax & 255;
    if (active.count) {
        /* The game's six-slot aggregation list uses byte IDs. The full ID is
         * restored at the item descriptor lookup below, after grouping. */
        item = active.item;
    } else if (item == 255 && addr >= DROP_TABLE && addr < DROP_TABLE + 420 * 4) {
        /* 0x004395D0 maps the game's ROM window at 0x08000000 to 0x014997BC. */
        item = MEM8(0x014997BCu + ((addr ^ 1u) - 0x08000000u));
    }
    if (item < 271 && item != 255) {
        g_eax = item & 255;
        ff6_log("cheats: drop %u", item);
    }
}

/* The next instruction adds one to this group's count. Saturate before the byte
 * store, including a six-enemy formation at 99 items each. */
static void quantity(void) {
    recomp_lookup(READ_BYTE)();
    if (!active.count) return;
    unsigned total = (g_eax & 255) + active.count;
    g_eax = (total > 99 ? 99 : total) - 1;
}

static void descriptor(void) {
    if (active.count) {
        MEM16(RAM(0x2f35)) = active.item;
        MEM16(ITEM_ARG) = active.item;
    }
    recomp_lookup(0x00AE4F70u)();
}

/* The port packs item bit 8 into quantity bit 7 in the inventory. Match its
 * extended-item path at AE119D, after the ordinary count write at AE16F2. */
static void grant(void) {
    if (active.count && active.item >= 256) MEM8(RAM(0x2e75)) |= 0x80;
    recomp_lookup(0x00AE4030u)();
}

void ff6_cheats_install(void) {
    ff6_callsite_install(0x00ADDEAAu, experience);
    ff6_callsite_install(0x00AE18CAu, gil);
    ff6_callsite_install(0x00AE095Bu, drop);
    ff6_callsite_install(0x00AE130Du, quantity);
    ff6_callsite_install(0x00AE15E0u, descriptor);
    ff6_callsite_install(0x00AE16FAu, grant);
}
