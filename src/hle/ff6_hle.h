/*
 * ff6_hle.h - AtmaRecomp's import shims take precedence over pcrecomp's win32hle.
 *
 * Shim ABI (win32hle.h): a shim is void(void); g_esp points at [ret][arg0][arg1]...; A32(i) reads
 * argument i; RET(eax, n) returns and pops the return address plus n argument dwords. __stdcall
 * (KERNEL32, thiscall methods) pops its arguments: n = argc. __cdecl (MSVCR120, SDL2, steam_api
 * flat functions) does not: n = 0. Guest memory is mapped at g_mem_base: 0, or 64 GiB in the shifted
 * build (src/host/guest_shift.h). A guest address becomes a host pointer only through GPTR, ADDR or
 * MEM*; a host pointer into guest memory becomes a guest address with GVA.
 */
#pragma once
#include <stdint.h>
#include <stddef.h>
#include "recomp_types.h"
#include "win32hle.h"

#define GPTR(v)  hle_ptr((uint32_t)(v))
#define GVA(p)   ((uint32_t)(uintptr_t)(p))

/* Register every FF6 shim table. Call before recomp_host_init(). */
void ff6_hle_register(void);

/* The DLL's mapped base and the lift compiled for that address. */
typedef struct {
    uint32_t base;
    const recomp_dispatch_entry_t *table;
    uint32_t count;
} ff6_module_layout;

const ff6_module_layout *ff6_reserve_module(const char *file, uint32_t span,
                                          const ff6_module_layout *layouts, size_t count);
/* Populate the reservation, bind imports and exports, then run DllMain. 0 on success. */
int ff6_load_module(const char *file, const ff6_module_layout *layout, uint32_t span,
                    uint32_t exe_base, const win32hle_shim *keep);
/* Log what already holds part of the guest range [lo, hi) in this process. */
void ff6_log_owners(const char *what, uint32_t lo, uint32_t hi);
/* The i-th loaded DLL's guest range [*lo, *hi) (wherever it was mapped); 0 past the last one. */
int ff6_module_range(int i, uint32_t *lo, uint32_t *hi);

extern const win32hle_shim ff6_kernel32[];
extern const win32hle_shim ff6_msvcr120[];
extern const win32hle_shim ff6_msvcr120_ext[];
extern const win32hle_shim ff6_msvcp120[];
extern const win32hle_shim ff6_sdl2[];
void ff6_sdl_install_hooks(void);
void ff6_set_touch_buttons(int buttons);
/* Game thread, GL context current: 1 swaps at the interval the game asked for, 0 never waits. */
void ff6_sdl_vsync(int on);
void ff6_sdl_present_every(int n);           /* a sped-up battle: show one frame in n */
/* Game thread: press an SDL_GameControllerButton on the game's first controller (down, then up),
 * through the game's own event polling; ff6_pad_idle() once it has been released. */
void ff6_pad_press(int button);
int ff6_pad_idle(void);
/* Game thread: the game's speed (battle or game speed); a press and its release last 1/s as long. */
void ff6_pad_speed(int s);
extern const win32hle_shim ff6_opengl32[];
extern const win32hle_shim ff6_ole32[];
uint32_t ff6_xaudio2_create(uint32_t *out);
extern const win32hle_shim ff6_debug[];

/* The IAT slot through which the image at exe_base imports `name` from `dll` (ff6_modules.c). */
uint32_t *ff6_iat_slot(uint32_t exe_base, const char *dll, const char *name);
/* Developer probes (src/host/ff6_debug.c), each behind its own FF6_* switch. */
void ff6_debug_install(uint32_t exe_base);
void ff6_debug_frame(void);                 /* once per presented frame (FF6_MEMFIND) */
void ff6_companion_install(void);            /* in-game Continue hook */
void ff6_gl_install_widescreen(void);
/* The Auto-Dash icon, shown only for a few seconds after Auto-Dash is turned on or off. */
void ff6_gl_install_dash_icon(void);
/* At each frame's end, before the swap: with Widescreen on, a 3:2 screen's side bars get a blurred,
 * dimmed copy of the picture (only when shown, 1). Also ends the frame's widescreen bookkeeping. */
void ff6_gl_side_fill(int shown);
/* Whether the game cleared or drew anything since the last call (once per swap). */
int ff6_gl_frame_drawn(void);
void ff6_autosave_background(void);
int ff6_companion_autosaves(void);            /* autosaves written so far (any thread) */
int ff6_battle_speed(void);                    /* the chosen battle speed, 1-4 (any thread) */
int ff6_encounter_rate(void);                  /* the requested rate, even while the game waits */
void ff6_set_battle_speed(int s);              /* 1-4, or 0 for the next one after 4x: 1x (R3, the panel) */
int ff6_game_speed(void);                      /* the chosen game speed (field, world map), 1-4 (any thread) */
void ff6_set_game_speed(int s);                /* as ff6_set_battle_speed, out of battle */
int ff6_companion_playing(void);               /* game thread: a game is played (its clock runs) */
int ff6_text_input_active(void);               /* the game wants the keyboard (name entry); any thread */
void ff6_companion_frame(void);             /* once per presented frame: the companion snapshot */
int ff6_companion_state(char *out, int cap);  /* the latest snapshot (JSON), any thread */
/* The companion panel's settings, from the UI thread; applied on the game thread. */
enum { FF6_PANEL_SPEED = 1, FF6_PANEL_ENCOUNTERS = 2, FF6_PANEL_SAVE = 3, FF6_PANEL_BATTLE = 4, FF6_PANEL_AUTO = 5,
       FF6_PANEL_SOUND = 6, FF6_PANEL_GAME_SPEED = 7, FF6_PANEL_LANGUAGE = 8 };
/* The game's text language (src/host/ff6_language.c): FF6.exe's text slot, 0-12 but not 2
 * (0 Japanese, 1 English, 3 German ... 12 Brazilian Portuguese). FF6_LANGUAGE sets it at start;
 * FF6_PANEL_LANGUAGE's value changes it from the next frame. */
void ff6_language_install(void);
void ff6_set_language(int language);           /* any thread */
int ff6_language(void);                        /* the language shown (any thread) */
void ff6_language_frame(void);                 /* game thread, once per presented frame */
/* FF6_PANEL_SPEED's value: a battle speed (1-4), or 0 for the next one; FF6_PANEL_GAME_SPEED's
 * the same for the game speed.
 * FF6_PANEL_ENCOUNTERS' value: random battles in percent of the game's own (0, 50, 100, 200);
 * FF6_ENCOUNTERS sets it at start. */
/* The touch battle menu (src/host/ff6_battle_menu.c). FF6_PANEL_BATTLE's value is
 * op << 16 | arg: PAD an SDL_GameControllerButton, COMMAND a place in the command list, ITEM an
 * item ID (Items, then that item, stopping at its target), LIST a place in the open list,
 * TARGET a place in the target list, FIELD_ITEM an item ID | party place << 12 (the game's own
 * Items menu, outside battles). */
enum { FF6_BATTLE_PAD = 1, FF6_BATTLE_COMMAND = 2, FF6_BATTLE_ITEM = 3, FF6_BATTLE_LIST = 4, FF6_BATTLE_TARGET = 5,
       FF6_FIELD_ITEM = 6 };
int ff6_battle_menu_request(int op, int arg);
void ff6_battle_auto_install(void);
int ff6_battle_auto_enabled(void);
void ff6_battle_auto_toggle(void);
int ff6_battle_sound(int id);                  /* one of the game's sound effects, next frame */
int ff6_companion_menu_open(void);             /* game thread: a menu (the dispatcher) is running */
int ff6_companion_in_battle(void);
const char *ff6_companion_scene(void);        /* "battle", "world" (the world map) or "field" */
void ff6_battle_menu_frame(void);              /* game thread, every frame */
int ff6_battle_menu_json(char *out, int cap);  /* game thread: ,"bm":... for the snapshot */
int ff6_companion_set(int what, int value);   /* returns the request number for a save */
int ff6_companion_load(const unsigned char *data, int size);
int ff6_companion_cancel_load(int request);
int ff6_companion_party_ready(void);          /* game thread: someone is in a party */
unsigned ff6_companion_play_seconds(void);    /* game thread: the live play time */
int ff6_title_menu_seen(void);                /* bit 0 title logo up, bit 1 its menu loaded (ff6_mods.c) */
int ff6_continue_prompt_open(void);          /* game thread: stock quicksave confirmation */
void ff6_companion_boost(int speed);          /* the whole game at this speed (the autoload); 1 ends it */
void ff6_audio_mute(int on);                  /* the game's sound silent; it fades back in (ff6_xaudio2.c) */
int ff6_frame_rate_x10(void);                 /* frames shown per second, in tenths (ff6_sdl2.c) */
/* The in-game settings panel (GameActivity), from the UI thread. */
void ff6_pause(int on);                       /* the game thread and its sound wait until 0 (ff6_sdl2.c) */
void ff6_audio_pause(int on);                 /* the sound stops where it is (ff6_xaudio2.c) */
void ff6_audio_background(int on);            /* independent Android lifecycle pause */
void ff6_audio_volume(int percent);           /* Game volume from now on (ff6_xaudio2.c) */
/* On the game thread, holding the machine: let the waiting audio callback run first (ff6_xaudio2.c).
 * Cheap when nothing waits. Called from lifted loops (recomp_yield_hook) and slow shims. */
void ff6_yield_machine(void);
void ff6_autosave_minutes(int minutes);       /* the autosave interval from now on, 0 off (ff6_companion.c) */
void ff6_leave_save(void);                    /* an autosave before the game leaves (ff6_companion.c) */
void ff6_cancel_leave_save(void);             /* cancel a request before writing starts */
int ff6_leave_state(void);                    /* 0 waiting, 1 saved, 2 failed */
int ff6_companion_can_save(void);             /* the player could save now (the last frame; any thread) */
extern const win32hle_shim ff6_steam[];

/* 64-bit and floating-point arguments (two dwords at A32(i), A32(i+1)). */
uint64_t ff6_a64(int i);
double   ff6_adouble(int i);

/* printf-style formatting of a guest format string with its arguments on the guest stack
 * starting at guest address argp (x86 cdecl varargs: 4 bytes per int/pointer, 8 per double and
 * long long). Writes at most cap-1 chars + NUL; returns the full length. */
int ff6_format(char *out, size_t cap, const char *fmt, uint32_t argp);

/* Guest address of the n-th vararg of the current shim with `fixed` named arguments. */
#define FF6_VARARGS(fixed) (g_esp + 4u + 4u * (uint32_t)(fixed))
