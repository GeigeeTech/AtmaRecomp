/*
 * ff6_mods.h - Atma Weapon-compatible mods in the game process (src/host/ff6_mods.c).
 */
#pragma once
#include <stdint.h>

/* Read the launcher's mod profile (NULL or "" = no mods) and index the enabled mods' files.
 * Call once, with the game folder as the current directory, before the game runs. */
void ff6_mods_init(const char *game_dir, const char *profile);

/* The host file that stands for the game-relative path `rel` ('/' separators, any case) when an
 * enabled mod provides one, else NULL. */
const char *ff6_mods_lookup(const char *rel);

/* Apply the profile's exe patches to FF6.exe mapped at `base` and report what each changed.
 * Returns the number of patches applied. */
int ff6_mods_patch_exe(uint32_t base);

/* Install the main.obb lookup hook (a mod's or a loose obb/ file wins over main.obb). */
void ff6_mods_install_hooks(void);

/* src/host/ff6_overrides.c: native handlers for one direct call site / one function entry. */
void ff6_callsite_install(uint32_t site, void (*handler)(void));
void ff6_override_install(uint32_t va, void (*handler)(void));
