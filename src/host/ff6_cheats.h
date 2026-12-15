#pragma once

/* Cheats.java sends one complete configuration, including zeroes for untouched stats. After the
 * stats come one word of abilities per character: CHEAT_SPELLS teaches all 54 spells, CHEAT_SKILL
 * the character's own set (Cyan's Bushido, Sabin's Blitzes, Strago's Lores, Mog's Dances, Gau's
 * Rages). */
enum { CHEAT_ACTORS = 14, CHEAT_STATS = 6, CHEAT_ABILITIES = 6 + CHEAT_ACTORS * CHEAT_STATS,
       CHEAT_WORDS = CHEAT_ABILITIES + CHEAT_ACTORS };
enum { CHEAT_SPELLS = 1, CHEAT_SKILL = 2 };
void ff6_cheats_set(const int values[CHEAT_WORDS]);
void ff6_cheats_install(void);
void ff6_cheats_frame(int safe);
