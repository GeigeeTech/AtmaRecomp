/* ff6_boot.h - boot and run the lifted FF6.exe (Android game process; a PC runner later). */
#pragma once
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* chdir to game_dir, lay out guest memory, map FF6.exe at 0x400000, bind its imports (unknown
 * ones to self-naming stubs), and call the lifted CRT entry on this thread. Returns the exit
 * code; most stops end the process instead (ff6_exit). */
/* mods_profile: the launcher's mod profile (src/host/ff6_mods.c), or NULL / "" for none */
int ff6_boot_and_run(const char *game_dir, const char *mods_profile);

/* One log line ("[ff6] ..."): stderr (the game log file) and, on Android, logcat. */
void ff6_log(const char *fmt, ...) __attribute__((format(printf, 1, 2)));

/* End the game process now, after flushing the log (stops, fatal errors). */
void ff6_exit(int code) __attribute__((noreturn));

/* Data imports (MSVCP120 vtables and static members, MSVCR120 variables): real guest memory
 * instead of function stubs. Called after the image is bound. Returns how many were set. */
int ff6_bind_data_imports(uint32_t image_base, const char *exe_path);

#ifdef __cplusplus
}
#endif
