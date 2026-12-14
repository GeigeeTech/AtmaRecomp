#pragma once

/* Cheats.java sends one complete configuration, including zeroes for untouched stats. */
enum { CHEAT_ACTORS = 14, CHEAT_STATS = 6, CHEAT_WORDS = 6 + CHEAT_ACTORS * CHEAT_STATS };
void ff6_cheats_set(const int values[CHEAT_WORDS]);
void ff6_cheats_install(void);
void ff6_cheats_frame(int safe);
