/*
 * ff6_boot.c - boot and run the lifted FF6.exe.
 * The layout picker is adapted from FF7Recomp src/host/ff7_boot.c (bhuiyah/ff7-recomp-android,
 * GPL-3.0).
 *
 * Maps the PE at its own VAs (flat memory: guest address == host address), reserves the guest
 * heap arena below 2 GB, binds every import (an unknown one to a self-naming stub, so the first
 * missing import stops the run with its name), gives the data imports real memory, then calls
 * the lifted CRT entry on the calling thread.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
#ifdef __ANDROID__
#include <android/log.h>
#endif
#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif
#include "guest_alloc.h"
#include "host.h"
#include "win32hle.h"
#include "ff6_boot.h"
#include "ff6_hle.h"
#include "ff6_mods.h"

/* Where the lift linked with this engine maps guest memory: guest_shift.h defines it in the shifted
 * build (64 GiB); the normal build has no such symbol, and guest addresses are host addresses. */
extern const uint64_t ff6_guest_base __attribute__((weak));

/* msvcp120.dll's lift (gen/msvcp120_recomp_dispatch.c). */
extern const recomp_dispatch_entry_t msvcp120_recomp_dispatch_table[];
extern const uint32_t msvcp120_recomp_dispatch_count;
/* ftgl.dll's lift (gen/ftgl_recomp_dispatch.c), made from a copy rebased to 0x10100000. */
extern const recomp_dispatch_entry_t ftgl_recomp_dispatch_table[];
extern const uint32_t ftgl_recomp_dispatch_count;
#ifndef FF6_DESKTOP_LIFT
extern const recomp_dispatch_entry_t fallback_msvcp120_recomp_dispatch_table[];
extern const uint32_t fallback_msvcp120_recomp_dispatch_count, fallback_msvcp120_image_base;
extern const recomp_dispatch_entry_t fallback_ftgl_recomp_dispatch_table[];
extern const uint32_t fallback_ftgl_recomp_dispatch_count, fallback_ftgl_image_base;
#endif

/* Preferred DLL addresses. When Android already uses them, the second lifts sit in the gap after
 * FF6.exe (0x01E20000, 0x01EA0000: tools/prepare_device_kit.py, DLL_FALLBACKS). */
#define MSVCP120_BASE 0x10000000u
#define MSVCP120_SPAN 0x71000u
#define FTGL_BASE     0x10100000u
#define FTGL_SPAN     0x7E000u

/* FF6.exe: image base 0x00400000, SizeOfImage 0x01A14000 (ends 0x01E14000). */
#define FF6_IMAGE_LO   0x00400000u
#define FF6_IMAGE_SIZE 0x01A14000u
/* The guest heap arena (also the guest thread stacks): uses its preferred address when free.
 * Otherwise use the largest free gap in [FF6_LAYOUT_MIN, FF6_LAYOUT_MAX).
 * FF6.exe is not large-address-aware: on Windows it had 2 GB of address space, and FTGL alone
 * builds 16 MB glyph atlases for the Japanese fonts. 1.25 GB, reserved MAP_NORESERVE, costs
 * memory only as the game touches it. */
#define FF6_ARENA_LO   0x20000000u
#define FF6_ARENA_HI   0x70000000u   /* 1.25 GB */
#define FF6_ARENA_NEED 0x06000000u   /* 96 MB at least */
#define FF6_LAYOUT_MIN 0x02000000u   /* above the exe image */
#define FF6_LAYOUT_MAX 0x80000000u   /* guest pointers stay positive as 32-bit ints */

void ff6_log(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    char line[1024];
    vsnprintf(line, sizeof line, fmt, ap);
    va_end(ap);
    fprintf(stderr, "[ff6] %s\n", line);
    fflush(stderr);
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_INFO, "AtmaRecomp", "%s", line);
#endif
}

void ff6_exit(int code) {
    ff6_log("game process exits with code %d", code);
    fflush(stdout);
    fflush(stderr);
    _exit(code);
}

static int pick_layout(uint32_t *alo, uint32_t *ahi) {
    *alo = FF6_ARENA_LO; *ahi = FF6_ARENA_HI;
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return 0;
    static uint32_t occ[2048][2];
    int n = 0;
    char line[512];
    while (fgets(line, sizeof line, f) && n < 2048) {
        unsigned long long a, b;
        if (sscanf(line, "%llx-%llx", &a, &b) != 2 || b <= (unsigned long long)g_mem_base) continue;
        a = a > (unsigned long long)g_mem_base ? a - (unsigned long long)g_mem_base : 0;
        b -= (unsigned long long)g_mem_base;
        if (a >= FF6_LAYOUT_MAX) continue;
        occ[n][0] = (uint32_t)a; occ[n][1] = (uint32_t)(b < FF6_LAYOUT_MAX ? b : FF6_LAYOUT_MAX); n++;
    }
    fclose(f);
    int clash = 0;
    for (int i = 0; i < n; i++)
        if (occ[i][0] < FF6_ARENA_HI && occ[i][1] > FF6_ARENA_LO) clash = 1;
    if (!clash) return 0;
    uint32_t best_lo = 0, best_hi = 0, at = FF6_LAYOUT_MIN;
    for (int i = 0; i <= n; i++) {
        uint32_t end = i < n ? occ[i][0] : FF6_LAYOUT_MAX;
        if (i < n && occ[i][1] <= at) continue;
        if (end > at && end - at > best_hi - best_lo) { best_lo = at; best_hi = end; }
        if (i < n && occ[i][1] > at) at = occ[i][1];
    }
    best_lo = (best_lo + 0xFFFFFu) & ~0xFFFFFu;
    best_hi &= ~0xFFFFFu;
    if (best_hi <= best_lo || best_hi - best_lo < FF6_ARENA_NEED) {
        ff6_log("no room for the game's memory: [0x%08X,0x%08X) is in use and no 96 MB gap is left below 0x%08X",
                FF6_ARENA_LO, FF6_ARENA_HI, FF6_LAYOUT_MAX);
        return -1;
    }
    *alo = best_lo;
    *ahi = best_hi - best_lo > FF6_ARENA_HI - FF6_ARENA_LO ? best_lo + (FF6_ARENA_HI - FF6_ARENA_LO) : best_hi;
    ff6_log("[0x%08X,0x%08X) is in use: guest heap moved to [0x%08X,0x%08X)", FF6_ARENA_LO, FF6_ARENA_HI, *alo, *ahi);
    return 0;
}

/* Reproduce a device that already uses a low range (files/env.txt): host addresses on purpose, so
 * the shifted build runs with it taken too. */
static void test_conflict_at(uint32_t base, uint32_t span) {
    void *p = mmap((void *)(uintptr_t)base, span, PROT_NONE,
                   MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
    if (p == (void *)(uintptr_t)base) ff6_log("collision test: reserved 0x%08X-0x%08X", base, base + span);
    else if (p != MAP_FAILED) munmap(p, span);
}

/* Android holds addresses this build needs. Tell the launcher (DeviceBuild.shifted): its next build
 * maps guest memory at 64 GiB instead, clear of everything in the low 4 GB. */
static int range_taken(int code) {
    const char *marker = getenv("FF6_RANGE_TAKEN");
    if (marker && *marker && !g_mem_base) {
        FILE *f = fopen(marker, "w");
        if (f) { fprintf(f, "%d\n", code); fclose(f); }
        ff6_log("the next Play builds the game for another place in memory");
    }
    return code;
}

int ff6_boot_and_run(const char *game_dir, const char *mods_profile) {
    if (chdir(game_dir) != 0) {
        ff6_log("cannot open the game folder %s: %s", game_dir, strerror(errno));
        return 66;
    }
    ff6_mods_init(game_dir, mods_profile);
    if (&ff6_guest_base) g_mem_base = (ptrdiff_t)ff6_guest_base;
    if (g_mem_base) ff6_log("guest memory at 0x%llX (the shifted build)", (unsigned long long)g_mem_base);
    const char *test_image = getenv("FF6_TEST_IMAGE_CONFLICT");
    if (test_image && !strcmp(test_image, "1")) test_conflict_at(FF6_IMAGE_LO, FF6_IMAGE_SIZE);
    /* pe_loader maps with MAP_FIXED, which would silently replace whatever is there: check the
     * image range is free first. */
    void *probe = mmap(GPTR(FF6_IMAGE_LO), FF6_IMAGE_SIZE, PROT_NONE,
                       MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
    if (probe == MAP_FAILED || probe != GPTR(FF6_IMAGE_LO)) {
        ff6_log("FF6.exe's address range 0x%08X-0x%08X is in use in this process (%s)",
                FF6_IMAGE_LO, FF6_IMAGE_LO + FF6_IMAGE_SIZE, probe == MAP_FAILED ? strerror(errno) : "moved");
        if (probe != MAP_FAILED) munmap(probe, FF6_IMAGE_SIZE);
        ff6_log_owners("FF6.exe", FF6_IMAGE_LO, FF6_IMAGE_LO + FF6_IMAGE_SIZE);
        return range_taken(67);
    }
    munmap(probe, FF6_IMAGE_SIZE);

    const ff6_module_layout msvcp120_layouts[] = {
        {MSVCP120_BASE, msvcp120_recomp_dispatch_table, msvcp120_recomp_dispatch_count},
#ifndef FF6_DESKTOP_LIFT
        {fallback_msvcp120_image_base, fallback_msvcp120_recomp_dispatch_table, fallback_msvcp120_recomp_dispatch_count},
#endif
    };
    const ff6_module_layout ftgl_layouts[] = {
        {FTGL_BASE, ftgl_recomp_dispatch_table, ftgl_recomp_dispatch_count},
#ifndef FF6_DESKTOP_LIFT
        {fallback_ftgl_image_base, fallback_ftgl_recomp_dispatch_table, fallback_ftgl_recomp_dispatch_count},
#endif
    };
    const char *test_conflict = getenv("FF6_TEST_DLL_CONFLICT");
    if (test_conflict && !strcmp(test_conflict, "1")) {
        test_conflict_at(MSVCP120_BASE, MSVCP120_SPAN);
        test_conflict_at(FTGL_BASE, FTGL_SPAN);
    }
    /* Reserve the selected addresses before picking a guest heap that might cover them. */
    const ff6_module_layout *msvcp120 = ff6_reserve_module("msvcp120.dll", MSVCP120_SPAN, msvcp120_layouts,
                                                         sizeof msvcp120_layouts / sizeof *msvcp120_layouts);
    if (!msvcp120) return range_taken(72);
    const ff6_module_layout *ftgl = ff6_reserve_module("ftgl.dll", FTGL_SPAN, ftgl_layouts,
                                                     sizeof ftgl_layouts / sizeof *ftgl_layouts);
    if (!ftgl) return range_taken(73);

    uint32_t arena_lo, arena_hi;
    if (pick_layout(&arena_lo, &arena_hi) != 0) return range_taken(70);
    if (guest_alloc_init(arena_lo, arena_hi) != 0) {
        ff6_log("could not reserve the guest heap [0x%08X,0x%08X)", arena_lo, arena_hi);
        return 70;
    }
    ff6_log("game folder %s; guest heap [0x%08X,0x%08X)", game_dir, arena_lo, arena_hi);

    ff6_hle_register();          /* FF6's shims first: a name here wins over win32hle's */
    recomp_host_init();
    if (getenv("FF6_TRACE_IMPORTS")) win32hle_trace = 1;
    if (recomp_host_boot_permissive("FF6.exe") != 0) {
        ff6_log("could not map FF6.exe in %s", game_dir);
        return 71;
    }
    int data = ff6_bind_data_imports(FF6_IMAGE_LO, "FF6.exe");
    ff6_log("data imports given memory: %d", data);
    ff6_mods_patch_exe(FF6_IMAGE_LO);   /* Atma Weapon's .dif/.ips patches to ff6.exe */
    ff6_mods_install_hooks();
    /* Keep the C++ library's mutex and condition functions on the FF6 shims. */
    if (ff6_load_module("msvcp120.dll", msvcp120, MSVCP120_SPAN, FF6_IMAGE_LO, ff6_msvcp120) != 0) {
        ff6_log("could not load msvcp120.dll from the game folder");
        return 72;
    }
    /* FTGL's OpenGL, CRT and C++ throw-helper imports use FF6 shims. */
    if (ff6_load_module("ftgl.dll", ftgl, FTGL_SPAN, FF6_IMAGE_LO, NULL) != 0) {
        ff6_log("could not load ftgl.dll from the game folder");
        return 73;
    }
    ff6_debug_install(FF6_IMAGE_LO);
    ff6_companion_install();
    ff6_language_install();
    ff6_battle_auto_install();
    ff6_gl_install_widescreen();
    ff6_gl_install_dash_icon();
    recomp_yield_hook = ff6_yield_machine;     /* long frames let the audio callback in */
    ff6_sdl_install_hooks();
    ff6_log("calling lifted entry 0x%08X", recomp_host_entry());
    uint32_t rc = recomp_host_run();
    ff6_log("entry returned 0x%08X", rc);
    return (int)rc;
}
