/*
 * ff6_sdl2.c - SDL2.dll (2.0.4, 32-bit) for FF6.exe, on the real SDL2 (2.30, external/SDL2) that
 * owns the Android window, the GLES context and input.
 *
 * SDL's C API is __cdecl: RET(x, 0). What changes between the game's 32-bit SDL and ours:
 *   - Handles (SDL_Window*, SDL_GLContext, SDL_GameController*, SDL_Joystick*) are 64-bit host
 *     pointers here: the game gets small guest handles (0x6A1xxxxx...) mapped back in hmap.
 *   - Structures: SDL_Event (56 bytes) has the same layout on both sides for every event the game
 *     can get, except those carrying pointers (drop, user, syswm, extended text editing), which
 *     are filtered; SDL_DisplayMode ends with a pointer (20 bytes for the game); SDL_Surface is
 *     only the window icon here, so the game gets a 32-bit copy of the header and nothing more.
 *   - Strings SDL returns (SDL_GetError, controller names) are copied into guest memory.
 *   - The GL context is GLES2 whatever the game asks (its desktop GL 1.x goes through gl4es,
 *     src/gfx/ff6_gl4es.c); gl4es starts once that context exists.
 * Calls that can block (event pump: SDL waits there while the app is paused; buffer swap: vsync)
 * release the machine lock, so other guest threads run meanwhile.
 *
 * SDL_malloc'd memory is guest memory (the game frees it with SDL_free, or passes it around as
 * a guest pointer). Character name entry uses SDL's Android keyboard and text events.
 */
#include <ctype.h>
#include <stdatomic.h>
#include <string.h>
#include <SDL.h>
#include "guest_alloc.h"
#include "ff6_hle.h"
#include "ff6_boot.h"
#include "ff6_gfx.h"
#include "ff6_mods.h"

/* ---- handles -------------------------------------------------------------------------------- */
enum { H_WINDOW, H_CONTEXT, H_PAD, H_JOY, H_KINDS };
#define H_SLOTS 64
static void *g_hmap[H_KINDS][H_SLOTS];

static uint32_t h_put(int kind, void *p) {
    if (!p) return 0;
    int free_slot = -1;
    for (int i = 0; i < H_SLOTS; i++) {
        if (g_hmap[kind][i] == p) return 0x6A000000u | ((uint32_t)(kind + 1) << 20) | ((uint32_t)(i + 1) << 4);
        if (!g_hmap[kind][i] && free_slot < 0) free_slot = i;
    }
    if (free_slot < 0) { ff6_log("STOP: SDL handle table %d is full", kind); ff6_exit(98); }
    g_hmap[kind][free_slot] = p;
    return 0x6A000000u | ((uint32_t)(kind + 1) << 20) | ((uint32_t)(free_slot + 1) << 4);
}
static void *h_get(int kind, uint32_t h) {
    if (!h) return NULL;
    uint32_t k = ((h >> 20) & 0xF) - 1, i = ((h >> 4) & 0xFFFF) - 1;
    if ((h & 0xFF000000u) != 0x6A000000u || k != (uint32_t)kind || i >= H_SLOTS) {
        ff6_log("STOP: bad SDL handle 0x%08X (expected kind %d)", h, kind);
        ff6_exit(98);
    }
    return g_hmap[kind][i];
}
static void h_del(int kind, uint32_t h) {
    uint32_t i = ((h >> 4) & 0xFFFF) - 1;
    if (h && i < H_SLOTS) g_hmap[kind][i] = NULL;
}

/* A guest copy of a host string, in a small ring (names are read right away). */
static uint32_t guest_str(const char *s) {
    static char *ring[8];
    static int next;
    if (!s) return 0;
    if (!ring[0]) for (int i = 0; i < 8; i++) ring[i] = guest_malloc(256);
    char *g = ring[next++ & 7];
    snprintf(g, 256, "%s", s);
    return GVA(g);
}

static SDL_Window *g_window;            /* the game's one window: gl4es's default framebuffer */
static atomic_int touch_buttons = -1;
static SDL_Joystick *touch_pad;
static int touch_last;
static int touch_open_failed;

/* -1 hides the deck and disconnects its virtual pad. The UI thread publishes
 * the button state and the game thread changes SDL's device list. */
void ff6_set_touch_buttons(int buttons) {
    atomic_store(&touch_buttons, buttons);
}

static void touch_update(void) {
    static const SDL_GameControllerButton mapping[] = {
        SDL_CONTROLLER_BUTTON_DPAD_UP, SDL_CONTROLLER_BUTTON_DPAD_DOWN,
        SDL_CONTROLLER_BUTTON_DPAD_LEFT, SDL_CONTROLLER_BUTTON_DPAD_RIGHT,
        SDL_CONTROLLER_BUTTON_A, SDL_CONTROLLER_BUTTON_B,
        SDL_CONTROLLER_BUTTON_X, SDL_CONTROLLER_BUTTON_Y,
        SDL_CONTROLLER_BUTTON_LEFTSHOULDER, SDL_CONTROLLER_BUTTON_RIGHTSHOULDER,
        SDL_CONTROLLER_BUTTON_START, SDL_CONTROLLER_BUTTON_BACK,
    };
    int buttons = atomic_load(&touch_buttons);
    if (buttons < 0) {
        touch_open_failed = 0;
        if (!touch_pad) return;
        SDL_JoystickID id = SDL_JoystickInstanceID(touch_pad);
        for (int i = 0; i < SDL_NumJoysticks(); i++) {
            if (SDL_JoystickGetDeviceInstanceID(i) == id) {
                SDL_JoystickDetachVirtual(i);
                break;
            }
        }
        SDL_JoystickClose(touch_pad);
        touch_pad = NULL;
        touch_last = 0;
        return;
    }
    if (!SDL_WasInit(SDL_INIT_GAMECONTROLLER) || touch_open_failed) return;
    if (!touch_pad) {
        SDL_VirtualJoystickDesc desc = {
            .version = SDL_VIRTUAL_JOYSTICK_DESC_VERSION,
            .type = SDL_JOYSTICK_TYPE_GAMECONTROLLER,
            .naxes = SDL_CONTROLLER_AXIS_MAX,
            .nbuttons = SDL_CONTROLLER_BUTTON_MAX,
            .name = "AtmaRecomp Touch Controller",
        };
        int device = SDL_JoystickAttachVirtualEx(&desc);
        if (device >= 0) touch_pad = SDL_JoystickOpen(device);
        if (!touch_pad) {
            ff6_log("could not open touch controller: %s", SDL_GetError());
            if (device >= 0) SDL_JoystickDetachVirtual(device);
            touch_open_failed = 1;
            return;
        }
    }
    int changed = buttons ^ touch_last;
    if (!changed) return;
    for (unsigned i = 0; i < SDL_arraysize(mapping); i++) {
        if (changed & (1 << i))
            SDL_JoystickSetVirtualButton(touch_pad, mapping[i], (buttons >> i) & 1);
    }
    SDL_JoystickUpdate();
    touch_last = buttons;
}

static void fb_size(int *w, int *h) { if (g_window) SDL_GL_GetDrawableSize(g_window, w, h); }

/* ---- start-up (M1) -------------------------------------------------------------------------- */
static void s_SetMainReady(void) { SDL_SetMainReady(); RET(0, 0); }
static void s_malloc(void)       { RETP(guest_malloc(A32(0) ? A32(0) : 1), 0); }
static void s_free(void)         { if (A32(0)) guest_free(GPTR(A32(0))); RET(0, 0); }
static void s_isspace(void)      { RET(isspace((int)(A32(0) & 0xFF)) != 0, 0); }
static void s_wcslen(void) {                                  /* Windows wchar_t: 16-bit */
    const uint16_t *w = GPTR(A32(0));
    uint32_t n = 0;
    while (w[n]) n++;
    RET(n, 0);
}

/* SDL_iconv_string(tocode, fromcode, inbuf, inbytesleft): UTF-16LE (or UCS-2) -> UTF-8 is the
 * one conversion SDL's WinMain needs; anything else stops with the pair named. */
static void s_iconv_string(void) {
    const char *to = (const char *)GPTR(A32(0)), *from = (const char *)GPTR(A32(1));
    if (strcasecmp(to, "UTF-8") || (strcasecmp(from, "UTF-16LE") && strcasecmp(from, "UCS-2") && strcasecmp(from, "UTF-16"))) {
        ff6_log("STOP: SDL_iconv_string from %s to %s is not implemented", from, to);
        ff6_exit(98);
    }
    const uint16_t *w = GPTR(A32(2));
    uint32_t n = A32(3) / 2;
    char *out = guest_malloc(n * 3 + 1), *o = out;
    for (uint32_t i = 0; i < n && w[i]; i++) {
        uint32_t c = w[i];
        if (c >= 0xD800 && c < 0xDC00 && i + 1 < n && w[i + 1] >= 0xDC00 && w[i + 1] < 0xE000)
            c = 0x10000u + ((c - 0xD800u) << 10) + (w[++i] - 0xDC00u);
        if (c < 0x80) *o++ = (char)c;
        else if (c < 0x800) { *o++ = (char)(0xC0 | (c >> 6)); *o++ = (char)(0x80 | (c & 0x3F)); }
        else if (c < 0x10000) { *o++ = (char)(0xE0 | (c >> 12)); *o++ = (char)(0x80 | ((c >> 6) & 0x3F)); *o++ = (char)(0x80 | (c & 0x3F)); }
        else { *o++ = (char)(0xF0 | (c >> 18)); *o++ = (char)(0x80 | ((c >> 12) & 0x3F)); *o++ = (char)(0x80 | ((c >> 6) & 0x3F)); *o++ = (char)(0x80 | (c & 0x3F)); }
    }
    *o = 0;
    RETP(out, 0);
}

static void s_ShowSimpleMessageBox(void) {                    /* (flags, title, message, window) */
    ff6_log("MESSAGE BOX: %s: %s", A32(1) ? (const char *)GPTR(A32(1)) : "",
            A32(2) ? (const char *)GPTR(A32(2)) : "");
    RET(0, 0);
}

/* ---- init ----------------------------------------------------------------------------------- */
static void s_Init(void) {
    uint32_t flags = A32(0);
    int rc = SDL_Init(flags);
    ff6_log("SDL_Init(0x%X) = %d%s%s", flags, rc, rc ? ": " : "", rc ? SDL_GetError() : "");
    RET((uint32_t)rc, 0);
}
static void s_InitSubSystem(void) {
    int rc = SDL_InitSubSystem(A32(0));
    if (rc == 0) touch_update();
    RET((uint32_t)rc, 0);
}
static void s_WasInit(void)       { RET(SDL_WasInit(A32(0)), 0); }
static void s_Quit(void)          { SDL_Quit(); RET(0, 0); }
static void s_GetError(void) {
    static char *buf;
    if (!buf) buf = guest_malloc(512);
    snprintf(buf, 512, "%s", SDL_GetError());
    RETP(buf, 0);
}

/* ---- displays and the window ---------------------------------------------------------------- */
static void s_GetNumVideoDisplays(void) { RET((uint32_t)SDL_GetNumVideoDisplays(), 0); }
static void s_GetCurrentDisplayMode(void) {                   /* (index, SDL_DisplayMode *) */
    SDL_DisplayMode m;
    int rc = SDL_GetCurrentDisplayMode((int)A32(0), &m);
    uint32_t *g = GPTR(A32(1));
    if (rc == 0) {
        g[0] = m.format; g[1] = (uint32_t)m.w; g[2] = (uint32_t)m.h; g[3] = (uint32_t)m.refresh_rate; g[4] = 0;
        ff6_log("display %d: %dx%d @ %d Hz", (int)A32(0), m.w, m.h, m.refresh_rate);
    }
    RET((uint32_t)rc, 0);
}

static void s_CreateWindow(void) {                            /* (title, x, y, w, h, flags) */
    const char *title = A32(0) ? (const char *)GPTR(A32(0)) : "";
    uint32_t flags = A32(5);
    /* gl4es draws with GLES2 */
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_ES);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 2);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 0);
    /* fullscreen: Android's immersive mode, so the system bars do not take part of the screen */
    SDL_Window *w = SDL_CreateWindow(title, (int)A32(1), (int)A32(2), (int)A32(3), (int)A32(4),
                                     flags | SDL_WINDOW_OPENGL | SDL_WINDOW_FULLSCREEN);
    if (!w) {
        ff6_log("SDL_CreateWindow(%s, %dx%d, 0x%X) failed: %s", title, (int)A32(3), (int)A32(4), flags, SDL_GetError());
        RET(0, 0);
        return;
    }
    int ww, wh;
    SDL_GetWindowSize(w, &ww, &wh);
    ff6_log("SDL_CreateWindow(\"%s\", %dx%d asked, flags 0x%X): %dx%d", title, (int)A32(3), (int)A32(4), flags, ww, wh);
    if (!g_window) g_window = w;
    RET(h_put(H_WINDOW, w), 0);
}
static void s_DestroyWindow(void) {
    SDL_Window *w = h_get(H_WINDOW, A32(0));
    if (w == g_window) g_window = NULL;
    SDL_DestroyWindow(w);
    h_del(H_WINDOW, A32(0));
    RET(0, 0);
}
static void s_GetWindowFlags(void) { RET(SDL_GetWindowFlags(h_get(H_WINDOW, A32(0))), 0); }
static void s_GetWindowSize(void) {                           /* (window, int *w, int *h) */
    int w = 0, h = 0;
    SDL_GetWindowSize(h_get(H_WINDOW, A32(0)), &w, &h);
    if (A32(1)) *(int32_t *)GPTR(A32(1)) = w;
    if (A32(2)) *(int32_t *)GPTR(A32(2)) = h;
    RET(0, 0);
}
/* The Android window is the whole screen: size, fullscreen and raise requests change nothing. */
static void s_SetWindowSize(void)       { RET(0, 0); }
static void s_SetWindowFullscreen(void) { RET(0, 0); }
static void s_RaiseWindow(void)         { RET(0, 0); }
static void s_SetWindowIcon(void)       { RET(0, 0); }

/* SDL_CreateRGBSurfaceFrom(pixels, w, h, depth, pitch, R, G, B, A masks): only the window icon.
 * The game gets a 32-bit SDL_Surface header (flags, format, w, h, pitch, pixels, ..., refcount). */
static void s_CreateRGBSurfaceFrom(void) {
    uint32_t *s = guest_calloc(1, 64);
    s[0] = 0x00000001u;                                       /* SDL_PREALLOC */
    s[2] = A32(1); s[3] = A32(2); s[4] = A32(4); s[5] = A32(0);
    s[14] = 1;
    RETP(s, 0);
}
static void s_FreeSurface(void) { if (A32(0)) guest_free(GPTR(A32(0))); RET(0, 0); }

/* ---- GL ------------------------------------------------------------------------------------- */
static void s_GL_SetAttribute(void) {                         /* (attr, value) */
    int attr = (int)A32(0), value = (int)A32(1);
    switch (attr) {
        case SDL_GL_CONTEXT_MAJOR_VERSION: case SDL_GL_CONTEXT_MINOR_VERSION:
        case SDL_GL_CONTEXT_EGL: case SDL_GL_CONTEXT_FLAGS: case SDL_GL_CONTEXT_PROFILE_MASK:
            ff6_log("SDL_GL_SetAttribute(%d, %d): kept GLES2 (gl4es)", attr, value);
            RET(0, 0);
            return;
    }
    RET((uint32_t)SDL_GL_SetAttribute((SDL_GLattr)attr, value), 0);
}
static void s_GL_CreateContext(void) {
    SDL_Window *w = h_get(H_WINDOW, A32(0));
    SDL_GLContext c = SDL_GL_CreateContext(w);
    if (!c) { ff6_log("SDL_GL_CreateContext failed: %s", SDL_GetError()); RET(0, 0); return; }
    SDL_GL_MakeCurrent(w, c);
    int dw = 0, dh = 0;
    SDL_GL_GetDrawableSize(w, &dw, &dh);
    if (ff6_gl_init(fb_size) != 0) {
        ff6_log("STOP: could not load GLES for gl4es");
        ff6_exit(98);
    }
    ff6_log("GLES context created, drawable %dx%d; gl4es started", dw, dh);
    RET(h_put(H_CONTEXT, c), 0);
}
static void s_GL_DeleteContext(void) {
    SDL_GL_DeleteContext(h_get(H_CONTEXT, A32(0)));
    h_del(H_CONTEXT, A32(0));
    RET(0, 0);
}
static int g_swap_interval = 1, g_vsync_off;          /* the game's request; the panel's speed-up */
static void s_GL_SetSwapInterval(void) {
    g_swap_interval = (int)A32(0);
    RET((uint32_t)(g_vsync_off ? 0 : SDL_GL_SetSwapInterval(g_swap_interval)), 0);
}
void ff6_sdl_vsync(int on) {
    g_vsync_off = !on;
    SDL_GL_SetSwapInterval(on ? g_swap_interval : 0);
}
static uint32_t frames;                 /* the game's frames so far (shown or not) */

/* A sped-up battle (the companion's 2x-4x, Auto's 4x) runs the game's frame limiter N times
 * faster. Presenting every one of those frames does not work: Android's buffer queue blocks each
 * swap at the panel's refresh rate whatever the swap interval. At 120 Hz, that caps 4x at 2x;
 * at 60 Hz, it caps all speeds at 1x. Showing one frame in N avoids that cap. The
 * game still runs 60*N frames a second and the screen gets its usual 60. */
static int g_present_every = 1;
void ff6_sdl_present_every(int n) {
    g_present_every = n > 1 ? n : 1;
}

/* FF6 caches its window size during graphics initialization. The Android surface can resize
 * again once immersive mode settles or the activity resumes. Use the live drawable on the
 * next frame so the viewport and the game's window-to-scene input conversion agree. */
static void sync_guest_drawable(SDL_Window *window) {
    int width = 0, height = 0;
    SDL_GL_GetDrawableSize(window, &width, &height);
    if (width <= 0 || height <= 0 ||
        (MEM32(0x01CB48E8u) == (uint32_t)width && MEM32(0x01CB48ECu) == (uint32_t)height)) return;

    MEM32(0x01CB48E8u) = (uint32_t)width;
    MEM32(0x01CB48ECu) = (uint32_t)height;
    MEM32(0x01CB48F0u) = (uint32_t)width;
    MEM32(0x01CB48F4u) = (uint32_t)height;
    ff6_log("drawable resized to %dx%d", width, height);
}

/* The in-game settings' pause (ff6_pause, below). */
static atomic_int g_paused;
static int g_after_pause;                   /* game thread: bit 0 shown_frame, bit 1 frame_rate */

/* The frame log: every 1024 game frames (about 17 s at 60 fps), the measured rate, the slowest
 * frame and how many frames took over 25 ms (a visible hitch at 60 fps), with the scene. A battle
 * at 2-4x runs 120-240 frames a second on purpose and shows one in 2-4 of them. */
static void frame_rate(void) {
    static uint64_t window, last, worst;
    static unsigned samples, hitches;
    static double per_us;
    if (!per_us) per_us = (double)SDL_GetPerformanceFrequency() / 1e6;
    uint64_t now = (uint64_t)((double)SDL_GetPerformanceCounter() / per_us);   /* microseconds */
    if (g_after_pause & 2) {
        g_after_pause &= ~2;
        last = 0;
    }
    if (!last) {
        window = now;
        samples = 0;
        worst = 0;
        hitches = 0;
    } else {
        uint64_t dt = now - last;
        if (dt > worst) worst = dt;
        if (dt > 25000) hitches++;
        samples++;
    }
    last = now;
    if (++frames == 1) {
        ff6_log("first frame presented");
    } else if (samples == 1024) {
        double seconds = (double)(now - window) / 1e6;
        ff6_log("%u frames presented: %.1f fps, slowest %.1f ms, %u over 25 ms (%s, 1 in %d shown)", frames,
                seconds > 0 ? 1024.0 / seconds : 0.0, (double)worst / 1000.0, hitches,
                ff6_companion_scene(), g_present_every);
        window = now;
        samples = 0;
        worst = 0;
        hitches = 0;
    }
}

/* The launcher's frame rate counter (GameActivity, nativeFrameRate): the frames the screen
 * actually got each second, in tenths, measured over half a second. A sped-up battle runs more
 * game frames but shows one in N, so this stays at the display's 60. */
static atomic_int g_shown_rate;
int ff6_frame_rate_x10(void) { return atomic_load(&g_shown_rate); }

/* The in-game settings panel (GameActivity): the game thread waits at the end of a frame, with
 * the machine released, and the sound waits with it. The frame shown stays on the screen. After
 * a pause the counters below start over rather than count it as one long frame. */

void ff6_pause(int on) {
    atomic_store(&g_paused, on);
    ff6_audio_pause(on);
    ff6_log(on ? "paused (in-game settings)" : "resumed");
}

static void wait_while_paused(void) {
    if (!atomic_load(&g_paused)) return;
    int d = mach_release_all();
    while (atomic_load(&g_paused)) SDL_Delay(15);
    mach_reacquire(d);
    g_after_pause = 3;
}

static void shown_frame(void) {
    static uint64_t since;
    static unsigned shown;
    uint64_t now = SDL_GetPerformanceCounter(), hz = SDL_GetPerformanceFrequency();
    if (g_after_pause & 1) {
        g_after_pause &= ~1;
        since = 0;
        shown = 0;
    }
    shown++;
    if (!since) since = now;
    else if (now - since >= hz / 2) {
        atomic_store(&g_shown_rate, (int)((double)shown * 10.0 * (double)hz / (double)(now - since) + 0.5));
        shown = 0;
        since = now;
    }
}

/* FF6 suspends while its window has no input focus (SDL_WINDOWEVENT_FOCUS_LOST until
 * FOCUS_GAINED; its SoundSystem logs "system suspended") but keeps swapping, one frame with
 * nothing drawn and one with no picture in turn. Android's Recents (a swipe up from the bottom)
 * takes the focus and shows the game in a live card, so those frames put undefined buffers on
 * screen: static, flickering as the buffers took turns. Those frames are not presented, nor any
 * other with nothing drawn; the screen keeps the last picture. The game's frame limiter still
 * paces its loop; the wait below only keeps a loop with no swap to block it from running faster
 * than the frames it would have shown. */
static int g_unfocused;                 /* the game got FOCUS_LOST and not FOCUS_GAINED since */
static unsigned g_unpresented;          /* frames in a row not presented */

static void track_focus(const SDL_Event *e) {
    if (e->type != SDL_WINDOWEVENT) return;
    if (e->window.event == SDL_WINDOWEVENT_FOCUS_LOST) g_unfocused = 1;
    else if (e->window.event == SDL_WINDOWEVENT_FOCUS_GAINED) g_unfocused = 0;
}

static int skip_unpresentable_frame(void) {
    static uint64_t last, since;
    static int logged_undrawn;
    const uint64_t hz = SDL_GetPerformanceFrequency(), now = SDL_GetPerformanceCounter();
    if (ff6_gl_frame_drawn() && !g_unfocused) {
        /* A suspended game may hardly loop at all, so the gap is measured in time, not frames. */
        if (g_unpresented && now - since >= hz / 4) {
            ff6_log("presenting again after %.1f s (%u frames not presented)",
                    (double)(now - since) / (double)hz, g_unpresented);
            g_after_pause = 3;              /* the frame statistics skip the gap */
        }
        g_unpresented = 0;
        last = now;
        return 0;
    }
    if (!g_unpresented++) {
        since = now;
        if (g_unfocused) ff6_log("window not focused (game suspended): the screen keeps the last picture");
        else if (!logged_undrawn++) ff6_log("a frame with nothing drawn was not presented (logged once)");
    }
    const uint64_t frame = hz / (60u * (uint64_t)g_present_every);
    if (last && now - last < frame) {
        int d = mach_release_all();
        SDL_Delay((uint32_t)((frame - (now - last)) * 1000u / hz) + 1u);
        mach_reacquire(d);
    }
    last = SDL_GetPerformanceCounter();
    return 1;
}

static void s_GL_SwapWindow(void) {
    SDL_Window *w = h_get(H_WINDOW, A32(0));
    ff6_gl_pre_swap();
    if (skip_unpresentable_frame()) {
        ff6_gl_side_fill(0);                /* ends the frame's widescreen bookkeeping */
        ff6_companion_frame();
        wait_while_paused();
        RET(0, 0);
        return;
    }
    static int unshown;
    const int shown = !(g_present_every > 1 && ++unshown < g_present_every);
    ff6_gl_side_fill(shown);
    if (!shown) {
        /* drawn but not shown: the next frame draws over it (ff6_sdl_present_every) */
    } else {
        ff6_gl_pre_swap();                  /* the side fill's draws */
        unshown = 0;
        int d = mach_release_all();
        SDL_GL_SwapWindow(w);
        mach_reacquire(d);
        sync_guest_drawable(w);
        shown_frame();
    }
    frame_rate();
    ff6_debug_frame();
    ff6_language_frame();
    ff6_companion_frame();
    wait_while_paused();
    RET(0, 0);
}

/* ---- events --------------------------------------------------------------------------------- */
/* Events whose structures hold pointers, or that 2.0.4 did not have and that carry them. */
static int keep_event(SDL_Event *e) {
    switch (e->type) {
        case SDL_DROPFILE: case SDL_DROPTEXT:
            SDL_free(e->drop.file);
            return 0;
        case SDL_DROPBEGIN: case SDL_DROPCOMPLETE: case SDL_SYSWMEVENT:
            return 0;
        case SDL_TEXTEDITING_EXT:
            SDL_free(e->editExt.text);
            return 0;
    }
    return e->type < SDL_USEREVENT;
}
/* FF6_AUTOLOAD (the launcher's Save States): which save to load at the title, and its play time,
 * "<which>:<seconds>", pressed on the game's own controller once the title is up
 * (ff6_title_menu_seen):
 *   "c"    Continue (the menu's first item; a kept state was put in its slot), then A until
 *          the save is loaded (its question);
 *   "1"-"5" Load Game (two down, or one when there is no Continue above New Game), which opens
 *          on File n (autoload_first_tab), then confirm.
 * Loaded: the confirmation has closed and the live play time is the save's. The Continue prompt
 * already has the restored party and clock while it waits for Yes. The title shows the menu at
 * the first A; that A is pressed again if no menu follows within LOGO_RETRY frames.
 *
 * The launcher hides all this behind its "Loading your save" cover (GameActivity), so meanwhile
 * the game runs AUTOLOAD_SPEED times faster with its sound off (ff6_companion_boost,
 * ff6_audio_mute): the company logos and the title's menus pass in about a second instead of
 * nine, and nobody hears the title's music behind the cover. The waits below count the game's
 * frames, so they shrink with it. Gives up after 30 presses or AUTOLOAD_GIVE_UP_MS, which leaves
 * the title to the player at normal speed with its sound. */
#define AUTOLOAD_SPEED 8
#define AUTOLOAD_GIVE_UP_MS 15000u
enum {                                  /* game frames (60 a second at normal speed) */
    LOGO_SETTLE = 90, MENU_FADE = 72, AFTER_A = 90, AFTER_MOVE = 27, HOLD = 8, LOGO_RETRY = 240,
};
static SDL_JoystickID g_pad = -1;       /* the first controller the game opened */

/* The Load Game page opens on the file saved last: both of its layouts (0x0049FE20, 0x004A3A40)
 * read its number, 1-5 or 0 for none, from the block the game stores with its saves. While the
 * autoload runs, the page reads the file to load there instead. The number itself is put back at
 * once: the game writes that block out with its next save. */
#define LAST_SAVED_FILE 0x01CB1B50u
/* What the title menu (0x005C7000) lists besides New Game and Exit: bit 0 Load Game, bit 1 Continue,
 * first in the list and only there with a quicksave. */
#define TITLE_ITEMS 0x014599BDu
static int g_autoload_file;             /* 1-5 while the autoload is to load that File, or 0 */

static void autoload_first_tab(uint32_t page) {
    int file = g_autoload_file;
    uint8_t saved = MEM8(LAST_SAVED_FILE);
    if (file) MEM8(LAST_SAVED_FILE) = (uint8_t)file;
    recomp_lookup(page)();
    if (!file) return;
    MEM8(LAST_SAVED_FILE) = saved;
    ff6_log("autoload: Load Game opens on File %d (last saved: %d)", file, saved);
}
static void load_page(void) { autoload_first_tab(0x0049FE20u); }
static void load_page_2(void) { autoload_first_tab(0x004A3A40u); }

static void autoload_button(SDL_Event *e, int button, int down, Uint32 now) {
    memset(e, 0, sizeof *e);
    e->type = down ? SDL_CONTROLLERBUTTONDOWN : SDL_CONTROLLERBUTTONUP;
    e->cbutton.timestamp = now;
    e->cbutton.which = g_pad;
    e->cbutton.button = (Uint8)button;
    e->cbutton.state = down ? SDL_PRESSED : SDL_RELEASED;
}

static int autoload_event(SDL_Event *e) {
    static int on = -1, down, presses, step, file, menu_seen, button;
    static long expect = -1;
    static uint32_t next, released_at;
    static Uint32 started;
    static uint8_t script[16];
    static int length;
    if (on < 0) {
        const char *v = getenv("FF6_AUTOLOAD");
        on = v && (*v == 'c' || (*v >= '1' && *v <= '5')) && (!v[1] || v[1] == ':');
        if (on && v[1] == ':') expect = strtol(v + 2, NULL, 10);
        if (on) {
            g_autoload_file = file = *v == 'c' ? 0 : *v - '0';
            script[length++] = SDL_CONTROLLER_BUTTON_A;                 /* the title menu */
            if (file) {
                script[length++] = SDL_CONTROLLER_BUTTON_DPAD_DOWN;
                script[length++] = SDL_CONTROLLER_BUTTON_DPAD_DOWN;
                script[length++] = SDL_CONTROLLER_BUTTON_A;             /* Load Game */
                /* The menu can open without a focused tab, leaving its preview empty. */
                script[length++] = SDL_CONTROLLER_BUTTON_DPAD_RIGHT;
                script[length++] = SDL_CONTROLLER_BUTTON_DPAD_LEFT;
                script[length++] = SDL_CONTROLLER_BUTTON_DPAD_DOWN;     /* Yes, load this data */
                script[length++] = SDL_CONTROLLER_BUTTON_A;
            }
            ff6_log("autoload: will load %s%.0d at the title (%dx, sound off until then)",
                    file ? "File " : "Continue", file, AUTOLOAD_SPEED);
            ff6_companion_boost(AUTOLOAD_SPEED);
            ff6_audio_mute(1);
        }
    }
    if (!on || frames == 0) return 0;
    Uint32 now = SDL_GetTicks();
    if (!started) started = now;
    int timed_out = now - started > AUTOLOAD_GIVE_UP_MS;
    if (timed_out || presses >= 30) {
        if (down) {                                                     /* let go of it first */
            if (!timed_out && (int32_t)(frames - next) < 0) return 0;
            autoload_button(e, button, down = 0, now);
            return 1;
        }
        on = g_autoload_file = 0;
        ff6_companion_boost(1);
        ff6_audio_mute(0);
        if (timed_out) ff6_log("autoload: no game after %u s (%d presses); stopped", AUTOLOAD_GIVE_UP_MS / 1000, presses);
        else ff6_log("autoload: no game after %d presses; stopped", presses);
        return 0;
    }
    if (g_pad < 0) return 0;
    /* the first press waits for the title's logo, the others for its menu; no menu: again */
    int title = ff6_title_menu_seen();
    if (step == 1 && !(title & 2) && (int32_t)(frames - released_at) > LOGO_RETRY) step = 0;
    if (!(step == 0 ? title : title & 2)) return 0;
    long now_s = (long)ff6_companion_play_seconds();
    if (!down && step >= length && !ff6_continue_prompt_open() && ff6_companion_party_ready()
        && (expect < 0 || (now_s >= expect && now_s <= expect + 120))) {
        on = g_autoload_file = 0;
        ff6_companion_boost(1);
        ff6_audio_mute(0);
        ff6_log("autoload: the save is loaded (%d presses, play time %ld s, %u ms after the first frame)",
                presses, now_s, now - started);
        return 0;
    }
    if (!next) next = frames + LOGO_SETTLE;                             /* the logo settles */
    if (step > 0 && !menu_seen) {                                       /* the menu fades in */
        menu_seen = 1;
        next = frames + MENU_FADE;
        if (file && !(MEM8(TITLE_ITEMS) & 2)) step++;                   /* no Continue: one down less */
    }
    if ((int32_t)(frames - next) < 0) return 0;
    if (!down) button = step < length ? script[step] : SDL_CONTROLLER_BUTTON_A;
    autoload_button(e, button, !down, now);
    if (down) {
        step++;
        released_at = frames;
    } else {
        presses++;
    }
    next = frames + (down ? (button == SDL_CONTROLLER_BUTTON_A ? AFTER_A : AFTER_MOVE) : HOLD);
    down = !down;
    return 1;
}

/* Presses the companion asks for (ff6_pad_press, game thread): each one is a button down on the
 * game's first controller, then up 50 ms later, delivered by the game's own SDL_PollEvent as the
 * autoload's are. The real pad keeps working alongside. */
static int pad_queue[8], pad_head, pad_tail, pad_down = -1, pad_speed = 1;
static Uint32 pad_next;

void ff6_pad_speed(int s) {
    pad_speed = s < 1 ? 1 : s;
}

void ff6_pad_press(int button) {
    if ((pad_tail + 1) % 8 == pad_head) return;                     /* full: the caller re-measures */
    pad_queue[pad_tail] = button;
    pad_tail = (pad_tail + 1) % 8;
}

int ff6_pad_idle(void) {
    return pad_head == pad_tail && pad_down < 0 && (Sint32)(SDL_GetTicks() - pad_next) >= 0;
}

static int pad_event(SDL_Event *e) {
    if (g_pad < 0 || (pad_down < 0 && pad_head == pad_tail)) return 0;
    Uint32 now = SDL_GetTicks();
    if ((Sint32)(now - pad_next) < 0) return 0;
    int down = pad_down < 0;
    int button = down ? pad_queue[pad_head] : pad_down;
    memset(e, 0, sizeof *e);
    e->type = down ? SDL_CONTROLLERBUTTONDOWN : SDL_CONTROLLERBUTTONUP;
    e->cbutton.timestamp = now;
    e->cbutton.which = g_pad;
    e->cbutton.button = (Uint8)button;
    e->cbutton.state = down ? SDL_PRESSED : SDL_RELEASED;
    if (down) {
        pad_head = (pad_head + 1) % 8;
        pad_down = button;
        pad_next = now + 50 / pad_speed;                            /* at 4x: 12 ms, three game frames */
    } else {
        pad_down = -1;
        pad_next = now + 60 / pad_speed;                            /* the game sees the release */
    }
    return 1;
}

/* R3 steps the battle speed during battle and the game speed while a game is played out of
 * battle (1x, 2x, 3x, 4x, then 1x again). Consume its matching release as well, even if the
 * battle ended between the button press and release. */
static int battle_speed_event(const SDL_Event *event) {
    static SDL_JoystickID toggled_pad = -1;
    if (event->type == SDL_CONTROLLERDEVICEREMOVED && event->cdevice.which == toggled_pad)
        toggled_pad = -1;
    if ((event->type != SDL_CONTROLLERBUTTONDOWN && event->type != SDL_CONTROLLERBUTTONUP) ||
        event->cbutton.button != SDL_CONTROLLER_BUTTON_RIGHTSTICK) return 0;
    if (event->type == SDL_CONTROLLERBUTTONUP) {
        if (event->cbutton.which != toggled_pad) return 0;
        toggled_pad = -1;
        return 1;
    }
    int battle = ff6_companion_in_battle();
    if (!battle && !ff6_companion_playing()) return 0;
    if (toggled_pad != event->cbutton.which) {
        if (battle) ff6_set_battle_speed(0);
        else ff6_set_game_speed(0);
        toggled_pad = event->cbutton.which;
    }
    return 1;
}

static void s_PollEvent(void) {                               /* (SDL_Event *) */
    SDL_Event e;
    touch_update();
    if (A32(0) && pad_event(&e)) {
        memcpy(GPTR(A32(0)), &e, 56);
        RET(1, 0);
        return;
    }
    if (A32(0) && autoload_event(&e)) {
        memcpy(GPTR(A32(0)), &e, 56);
        RET(1, 0);
        return;
    }
    int got;
    uint32_t out = A32(0);
    do {
        int d = mach_release_all();
        if (!out) got = SDL_PollEvent(NULL);
        else while ((got = SDL_PollEvent(&e)) && !keep_event(&e)) {}
        mach_reacquire(d);
    } while (got && out && battle_speed_event(&e));
    if (got && out) {
        track_focus(&e);
        if (e.type == SDL_APP_WILLENTERBACKGROUND) {
            ff6_autosave_background();
            g_after_pause = 3;
        } else if (e.type == SDL_APP_DIDENTERFOREGROUND) {
            g_after_pause = 3;
        }
        memcpy(GPTR(out), &e, 56);
    }
    RET((uint32_t)got, 0);
}
/* Character name entry: the game starts text input when a name screen opens (and its main loop
 * may start it again), and stops it when the name is confirmed (confirm_name) and when the screen
 * closes. g_text_input is the game's request, for GameActivity (ff6_text_input_active). */
static atomic_int g_text_input;
int ff6_text_input_active(void) { return atomic_load(&g_text_input); }

static void s_StartTextInput(void) {
    if (!atomic_exchange(&g_text_input, 1)) ff6_log("text input: on (name entry)");
    SDL_StartTextInput();
    RET(0, 0);
}

static void stop_text_input(void) {
    if (atomic_exchange(&g_text_input, 0)) ff6_log("text input: off");
    SDL_StopTextInput();
#ifdef __ANDROID__
    /* SDL's own hide is skipped when its window has lost input focus, and it leaves its hidden
     * text field focused, so the keyboard can come back when the window regains focus (the
     * Thor's other display, a later name screen). GameActivity takes it down for good. */
    SDL_AndroidSendMessage(0x8000, 0); /* GameActivity.HIDE_GAME_KEYBOARD */
#endif
}

static void s_StopTextInput(void) { stop_text_input(); RET(0, 0); }

static void confirm_name(void) {
    recomp_lookup(0x004D3080u)();                  /* commit the name in the original game */
    stop_text_input();                            /* before the name-entry screen fades out */
}

void ff6_sdl_install_hooks(void) {
    ff6_callsite_install(0x004D2EA1u, confirm_name);
    ff6_callsite_install(0x0049F1B7u, load_page);
    ff6_callsite_install(0x004A44BDu, load_page_2);
}

/* ---- controllers ---------------------------------------------------------------------------- */
static void s_IsGameController(void) { RET(SDL_IsGameController((int)A32(0)), 0); }
static void s_GameControllerOpen(void) {
    SDL_GameController *c = SDL_GameControllerOpen((int)A32(0));
    if (c) ff6_log("controller %d opened: %s", (int)A32(0), SDL_GameControllerName(c));
    if (c && g_pad < 0) g_pad = SDL_JoystickInstanceID(SDL_GameControllerGetJoystick(c));
    RET(h_put(H_PAD, c), 0);
}
static void s_GameControllerClose(void) {
    SDL_GameControllerClose(h_get(H_PAD, A32(0)));
    h_del(H_PAD, A32(0));
    RET(0, 0);
}
static void s_GameControllerGetAxis(void) {
    int v = SDL_GameControllerGetAxis(h_get(H_PAD, A32(0)), (SDL_GameControllerAxis)(int)A32(1));
    RET((uint32_t)(int32_t)v, 0);
}
static void s_GameControllerGetJoystick(void) {
    RET(h_put(H_JOY, SDL_GameControllerGetJoystick(h_get(H_PAD, A32(0)))), 0);
}
static void s_GameControllerName(void)        { RET(guest_str(SDL_GameControllerName(h_get(H_PAD, A32(0)))), 0); }
/* FF6 enumerates the game controllers it opened, skipping non-controller SDL
 * devices. It passes that dense index back here and compares the name directly. */
static void s_GameControllerNameForIndex(void) {
    int index = (int)A32(0);
    for (int i = 0; index >= 0 && i < SDL_NumJoysticks(); i++) {
        if (!SDL_IsGameController(i)) continue;
        if (index-- == 0) {
            const char *name = SDL_GameControllerNameForIndex(i);
            if (name) RET(guest_str(name), 0);
            break;
        }
    }
    RET(guest_str(""), 0);
}
static void s_JoystickInstanceID(void) { RET((uint32_t)SDL_JoystickInstanceID(h_get(H_JOY, A32(0))), 0); }

const win32hle_shim ff6_sdl2[] = {
    { "SDL_SetMainReady",         s_SetMainReady },
    { "SDL_malloc",               s_malloc },
    { "SDL_free",                 s_free },
    { "SDL_isspace",              s_isspace },
    { "SDL_wcslen",               s_wcslen },
    { "SDL_iconv_string",         s_iconv_string },
    { "SDL_ShowSimpleMessageBox", s_ShowSimpleMessageBox },
    { "SDL_Init",                 s_Init },
    { "SDL_InitSubSystem",        s_InitSubSystem },
    { "SDL_WasInit",              s_WasInit },
    { "SDL_Quit",                 s_Quit },
    { "SDL_GetError",             s_GetError },
    { "SDL_GetNumVideoDisplays",  s_GetNumVideoDisplays },
    { "SDL_GetCurrentDisplayMode", s_GetCurrentDisplayMode },
    { "SDL_CreateWindow",         s_CreateWindow },
    { "SDL_DestroyWindow",        s_DestroyWindow },
    { "SDL_GetWindowFlags",       s_GetWindowFlags },
    { "SDL_GetWindowSize",        s_GetWindowSize },
    { "SDL_SetWindowSize",        s_SetWindowSize },
    { "SDL_SetWindowFullscreen",  s_SetWindowFullscreen },
    { "SDL_RaiseWindow",          s_RaiseWindow },
    { "SDL_SetWindowIcon",        s_SetWindowIcon },
    { "SDL_CreateRGBSurfaceFrom", s_CreateRGBSurfaceFrom },
    { "SDL_FreeSurface",          s_FreeSurface },
    { "SDL_GL_SetAttribute",      s_GL_SetAttribute },
    { "SDL_GL_CreateContext",     s_GL_CreateContext },
    { "SDL_GL_DeleteContext",     s_GL_DeleteContext },
    { "SDL_GL_SetSwapInterval",   s_GL_SetSwapInterval },
    { "SDL_GL_SwapWindow",        s_GL_SwapWindow },
    { "SDL_PollEvent",            s_PollEvent },
    { "SDL_StartTextInput",       s_StartTextInput },
    { "SDL_StopTextInput",        s_StopTextInput },
    { "SDL_IsGameController",     s_IsGameController },
    { "SDL_GameControllerOpen",   s_GameControllerOpen },
    { "SDL_GameControllerClose",  s_GameControllerClose },
    { "SDL_GameControllerGetAxis", s_GameControllerGetAxis },
    { "SDL_GameControllerGetJoystick", s_GameControllerGetJoystick },
    { "SDL_GameControllerName",   s_GameControllerName },
    { "SDL_GameControllerNameForIndex", s_GameControllerNameForIndex },
    { "SDL_JoystickInstanceID",   s_JoystickInstanceID },
    { 0, 0 }
};
