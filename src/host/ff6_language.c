/*
 * ff6_language.c - the language of the game's text: one of the 12 that FF6.exe carries.
 *
 * FF6.exe (SHA-1 235bc6bf...; NOTES.md, 2026-12-09 "Language"):
 *   - every text is a record of 13 slots: 0 Japanese, 1 English, 2 empty, 3 German, 4 French,
 *     5 Italian, 6 Spanish, 7 Simplified Chinese, 8 Traditional Chinese, 9 Korean, 10 Thai,
 *     11 Russian, 12 Brazilian Portuguese. obb/font/Arial-Bold.ttf has every character they use;
 *   - the slot shown is +0x3C of the settings object (the singleton at [0x01CA962C], made by
 *     0x005CBC60). userdata/settings.bin holds it, at the same offset: the 2015 launcher's
 *     settings page set it, and the game reads the file at 0x00460C4C (0x005CBB30). The game
 *     tests it as it draws (0 Japanese: the title logo, name entry, layout), and 0x00549880 hands
 *     it out;
 *   - the text manager ([0x01CA88DC], made by 0x005C47D0) copies it to its +0x28, which
 *     0x005C5CD0 hands out, and to its windows' +0x14, clearing their +0x24: the window at +0x38
 *     and those in the vector at +0x1C..+0x20 (0x28-byte entries, the window at +8). A window
 *     made later takes +0x28 (0x005C4BAB).
 * FF6_LANGUAGE (the launcher's Language) goes into the settings as soon as the file is read, before
 * the text manager is made; the game keeps it in settings.bin when it writes its settings.
 * ff6_set_language changes it while playing: on the game thread, as 0x005C47D0 does.
 */
#include <stdatomic.h>
#include <stdlib.h>
#include "recomp_types.h"
#include "ff6_boot.h"
#include "ff6_hle.h"
#include "ff6_mods.h"
#include "guest_alloc.h"

#define SETTINGS_PTR 0x01CA962Cu
#define SETTINGS_LANGUAGE 0x3Cu
#define SETTINGS_READ_CALL 0x00460C4Cu      /* call 0x005CBB30: userdata/settings.bin */
#define SETTINGS_READ 0x005CBB30u
#define TEXT_PTR 0x01CA88DCu
#define TEXT_LANGUAGE 0x28u
#define TEXT_WINDOW 0x38u
#define TEXT_WINDOWS 0x1Cu                  /* begin, end: 0x28-byte entries, the window at +8 */
#define WINDOW_LANGUAGE 0x14u
#define WINDOW_LAYOUT 0x24u

static const char *const NAMES[13] = {"Japanese", "English", "-", "German", "French", "Italian", "Spanish",
                                      "Simplified Chinese", "Traditional Chinese", "Korean", "Thai", "Russian",
                                      "Brazilian Portuguese"};

static int g_start = -1;                    /* FF6_LANGUAGE, or -1: settings.bin's own */
static atomic_int g_want = -1, g_now = 1;

static int valid(int language) {
    return language >= 0 && language <= 12 && language != 2;
}

static void window_language(uint32_t window, int language) {
    if (!window) return;
    MEM32(window + WINDOW_LANGUAGE) = (uint32_t)language;
    MEM32(window + WINDOW_LAYOUT) = 0;
}

/* Game thread. */
static void apply(int language) {
    uint32_t settings = MEM32(SETTINGS_PTR);
    if (settings) MEM32(settings + SETTINGS_LANGUAGE) = (uint32_t)language;
    uint32_t text = MEM32(TEXT_PTR);
    if (text) {
        MEM32(text + TEXT_LANGUAGE) = (uint32_t)language;
        window_language(MEM32(text + TEXT_WINDOW), language);
        uint32_t at = MEM32(text + TEXT_WINDOWS), end = MEM32(text + TEXT_WINDOWS + 4);
        for (int n = 0; at && at < end && n < 4096; at += 0x28, n++) window_language(MEM32(at + 8), language);
    }
    atomic_store(&g_now, language);
}

static void settings_read(void) {
    recomp_lookup(SETTINGS_READ)();
    uint32_t settings = MEM32(SETTINGS_PTR);
    if (!settings) return;
    int had = (int)MEM32(settings + SETTINGS_LANGUAGE);
    if (g_start >= 0) {
        MEM32(settings + SETTINGS_LANGUAGE) = (uint32_t)g_start;
        if (MEM32(TEXT_PTR)) apply(g_start);
    }
    int now = (int)MEM32(settings + SETTINGS_LANGUAGE);
    atomic_store(&g_now, now);
    ff6_log("language: %s (%d)%s", valid(now) ? NAMES[now] : "unknown", now,
            now != had ? ", settings.bin had another" : "");
}

void ff6_language_install(void) {
    const char *setting = getenv("FF6_LANGUAGE");
    if (setting && *setting && valid(atoi(setting))) g_start = atoi(setting);
    ff6_callsite_install(SETTINGS_READ_CALL, settings_read);
}

/* Any thread: the language from the next frame on. */
void ff6_set_language(int language) {
    if (valid(language)) atomic_store(&g_want, language);
}

int ff6_language(void) {
    return atomic_load(&g_now);
}

/* Game thread, once per presented frame. */
void ff6_language_frame(void) {
    if (atomic_load(&g_want) < 0 || !MEM32(SETTINGS_PTR)) return;
    int want = atomic_exchange(&g_want, -1);
    if (want < 0) return;
    if (want == (int)MEM32(MEM32(SETTINGS_PTR) + SETTINGS_LANGUAGE)) {
        atomic_store(&g_now, want);
        return;
    }
    apply(want);
    ff6_log("language: %s (%d) from now on", NAMES[want], want);
}
