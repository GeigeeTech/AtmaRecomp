/*
 * ff6_overrides.c - the run-time switches portable_guest.h tests on every lifted function entry
 * and every direct call site (one bit per byte of FF6.exe's .text, 0x00401000-0x00B44000).
 *
 * Handlers are installed before the game runs (ff6_callsite_install / ff6_override_install,
 * e.g. the main.obb lookup hook of src/host/ff6_mods.c); a set bit with no handler stops the run
 * with its address.
 */
#include <string.h>
#include "recomp_types.h"
#include "ff6_boot.h"

#define FF6_TEXT_LO 0x00401000u
#define FF6_TEXT_HI 0x00B44000u
#define FF6_BITS_WORDS (((FF6_TEXT_HI - FF6_TEXT_LO) + 31u) / 32u)

uint32_t ff6_override_bits[FF6_BITS_WORDS];
uint32_t ff6_callsite_bits[FF6_BITS_WORDS];
uint32_t ff6_callsite_cur;

typedef struct { uint32_t va; void (*fn)(void); } hook_t;
#define MAX_HOOKS 64
static hook_t g_entry[MAX_HOOKS], g_site[MAX_HOOKS];
static int g_n_entry, g_n_site;

static void set_bit(uint32_t *bits, uint32_t va) {
    if (va < FF6_TEXT_LO || va >= FF6_TEXT_HI) { ff6_log("STOP: hook outside FF6.exe's code: 0x%08X", va); ff6_exit(95); }
    bits[(va - FF6_TEXT_LO) >> 5] |= 1u << ((va - FF6_TEXT_LO) & 31u);
}

/* The handler runs in place of the call at `site` (the call instruction's VA): [esp] holds the
 * return slot and the arguments follow, as for the callee. It returns like the callee would
 * (RET), or calls the original through recomp_lookup. */
void ff6_callsite_install(uint32_t site, void (*fn)(void)) {
    if (g_n_site >= MAX_HOOKS) { ff6_log("STOP: too many call-site hooks"); ff6_exit(95); }
    g_site[g_n_site++] = (hook_t){site, fn};
    set_bit(ff6_callsite_bits, site);
}

/* The handler runs in place of the whole function at `va`. */
void ff6_override_install(uint32_t va, void (*fn)(void)) {
    if (g_n_entry >= MAX_HOOKS) { ff6_log("STOP: too many entry overrides"); ff6_exit(95); }
    g_entry[g_n_entry++] = (hook_t){va, fn};
    set_bit(ff6_override_bits, va);
}

void ff6_run_override(uint32_t va) {
    for (int i = 0; i < g_n_entry; i++) if (g_entry[i].va == va) { g_entry[i].fn(); return; }
    ff6_log("STOP: override bit set for 0x%08X but no handler is installed", va);
    ff6_exit(95);
}

void ff6_run_callsite(void) {
    uint32_t site = ff6_callsite_cur;
    for (int i = 0; i < g_n_site; i++) if (g_site[i].va == site) { g_site[i].fn(); return; }
    ff6_log("STOP: call-site hook bit set for 0x%08X but no handler is installed", site);
    ff6_exit(95);
}

/* RECOMP_CODE_MATCH: do the n bytes at guest va (masked) equal the lifted variant's bytes? */
int ff6_code_match(uint32_t va, const char *bytes, const char *mask, uint32_t n) {
    const unsigned char *mem = (const unsigned char *)(uintptr_t)va;
    for (uint32_t i = 0; i < n; i++)
        if ((mem[i] & (unsigned char)mask[i]) != ((unsigned char)bytes[i] & (unsigned char)mask[i]))
            return 0;
    return 1;
}
