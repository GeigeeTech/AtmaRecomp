/*
 * ff6_opengl32.c - OPENGL32.dll (and the two GL 1.3 entry points FF6 gets through glew32.dll) for
 * FF6.exe and ftgl.dll, on gl4es (src/gfx/ff6_gl4es.c): OpenGL 1.x with fixed function, client
 * arrays, immediate mode and display lists, drawn with GLES2.
 *
 * Every entry point is WINAPI (__stdcall): the shim pops its own arguments, RET(x, dwords).
 * GLfloat arguments are one dword (their bits), GLdouble two. Guest memory is flat, so a guest
 * pointer is a host pointer: client arrays (glVertexPointer...) can be read by gl4es at draw time,
 * and glGet* write straight into the game's memory. The game binds no buffer objects (it imports
 * none), so array pointers are always addresses.
 *
 * glew32.dll: _glewInit@0 succeeds; its __glewActiveTexture / __glewCompressedTexImage2D
 * variables hold the addresses of the glActiveTexture / glCompressedTexImage2D shims below
 * (src/host/ff6_data_imports.c).
 *
 * GLU32.dll (ftgl.dll's tessellator, used only by its polygon and extruded fonts; FF6 uses texture
 * fonts) is left to self-naming stubs, which stop with the name if ever called.
 */
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <time.h>
#define GL_GLEXT_PROTOTYPES 1
#include <GL/gl.h>
#include <GL/glext.h>
#include "guest_alloc.h"
#include "ff6_hle.h"
#include "ff6_boot.h"
#include "ff6_mods.h"

static float F(int i) { uint32_t u = A32(i); float f; memcpy(&f, &u, 4); return f; }
#define D(i)  ff6_adouble(i)
#define P(i)  GPTR(A32(i))
#define E(i)  ((GLenum)A32(i))
#define I(i)  ((GLint)A32(i))

/* The field uses a 480x320 projection. Add equally to both sides of that projection so
 * the camera center and the original pixel scale survive the switch to a wider drawable. */
static double g_camera_margin;
static int g_camera_width, g_camera_height;

/* The launcher's Widescreen (16:9) setting (FF6_WIDESCREEN=1). */
static int widescreen_on(void) {
    static int on = -1;
    if (on < 0) {
        const char *setting = getenv("FF6_WIDESCREEN");
        on = setting && !strcmp(setting, "1");
    }
    return on;
}

/* This frame's scene took the wide view (g_Viewport); cleared at each frame's end (ff6_gl_side_fill). */
static int g_wide_frame;
/* The viewport as last set (after widening). */
static int g_vp[4];

/* A quad's bounds in normalized device coordinates, through the current matrices. 0 if projective. */
static int quad_ndc(const float *min_max, float out[4]) {
    GLfloat pm[16], mv[16];
    glGetFloatv(GL_PROJECTION_MATRIX, pm);
    glGetFloatv(GL_MODELVIEW_MATRIX, mv);
    out[0] = out[2] = 9; out[1] = out[3] = -9;
    for (int a = 0; a < 2; a++) for (int b = 2; b < 4; b++) {
        float v[4] = {min_max[a], min_max[b], 0, 1}, e[4], c[4];
        for (int r = 0; r < 4; r++) e[r] = mv[r] * v[0] + mv[4 + r] * v[1] + mv[8 + r] * v[2] + mv[12 + r] * v[3];
        for (int r = 0; r < 4; r++) c[r] = pm[r] * e[0] + pm[4 + r] * e[1] + pm[8 + r] * e[2] + pm[12 + r] * e[3];
        if (c[3] == 0) return 0;
        float x = c[0] / c[3], y = c[1] / c[3];
        out[0] = fminf(out[0], x); out[1] = fmaxf(out[1], x);
        out[2] = fminf(out[2], y); out[3] = fmaxf(out[3], y);
    }
    return 1;
}

#define SCENE_RENDERER 0x0045F030u
#define DRAW_MAP_TILES 0x00449430u

/* The first pixel column right of a vertical edge at x pixels. GL's fill rule gives a pixel whose
 * center is on an edge to the right side, and the GPU's subpixel grid makes x +- 1/512 the same edge.
 * (Rounding x instead left a one-pixel gap at the right seam whenever the tiles' edge fell on a pixel
 * center: a thin line flickering on the right while walking, most often when running.) */
static int pixel_after_edge(double x) {
    return (int)ceil(x - 0.5 - 1.0 / 512);
}

/* The field tile renderer submits 16 columns of 32 scene units, including its scroll buffer.
 * Ask it for neighboring columns when the wider camera sees beyond that buffer. The scissor
 * keeps the extra draws from blending over tiles already drawn by the original call, and meets
 * the original tiles' edges pixel for pixel. */
static void draw_wide_map_tiles(void) {
    enum { ARG_COUNT = 21, PIXEL_SCROLL_X = 10, MAP_COLUMN = 12, TILE_WIDTH = 32, TILE_COLUMNS = 16 };
    if (g_camera_margin > 0) {
        uint32_t args[ARG_COUNT];
        for (int i = 0; i < ARG_COUNT; ++i) args[i] = A32(i);
        const int offset = (int)args[PIXEL_SCROLL_X];
        const double scale = g_camera_height / 320.0;
        const int left = pixel_after_edge((g_camera_margin - offset) * scale);
        const int right = pixel_after_edge((g_camera_margin - offset + TILE_COLUMNS * TILE_WIDTH) * scale);

        GLint clip[4] = {0, 0, g_camera_width, g_camera_height};
        if (glIsEnabled(GL_SCISSOR_TEST)) glGetIntegerv(GL_SCISSOR_BOX, clip);
        int clip_end = clip[0] + clip[2];
        if (offset >= 0 && offset < TILE_WIDTH && (left > clip[0] || right < clip_end)) {
            const int extra_columns = (int)((g_camera_margin + TILE_WIDTH - 1) / TILE_WIDTH) + 1;
            glPushAttrib(GL_SCISSOR_BIT);
            glEnable(GL_SCISSOR_TEST);
            if (left > clip[0]) {
                int end = left < clip_end ? left : clip_end;
                args[PIXEL_SCROLL_X] = (uint32_t)(offset + extra_columns * TILE_WIDTH);
                args[MAP_COLUMN] = A32(MAP_COLUMN) - (uint32_t)extra_columns;
                glScissor(clip[0], clip[1], end - clip[0], clip[3]);
                hle_call_guest(DRAW_MAP_TILES, ARG_COUNT, args);
            }
            if (right < clip_end) {
                int start = right > clip[0] ? right : clip[0];
                args[PIXEL_SCROLL_X] = (uint32_t)(offset - extra_columns * TILE_WIDTH);
                args[MAP_COLUMN] = A32(MAP_COLUMN) + (uint32_t)extra_columns;
                glScissor(start, clip[1], clip_end - start, clip[3]);
                hle_call_guest(DRAW_MAP_TILES, ARG_COUNT, args);
            }
            glPopAttrib();
        }
    }
    recomp_lookup(DRAW_MAP_TILES)();
}

void ff6_gl_install_widescreen(void) {
    ff6_callsite_install(0x0044ACCBu, draw_wide_map_tiles);
    ff6_callsite_install(0x0044ADF4u, draw_wide_map_tiles);
    ff6_callsite_install(0x0044AF08u, draw_wide_map_tiles);
}

/* Whether the game cleared or drew anything since the last swap: a clear, glDrawArrays, glBegin,
 * glCallList, glBitmap or glDrawPixels (its only ways to draw; it has no framebuffer objects, so
 * they all reach the screen). Our own side fill calls GL directly and does not count. */
static int g_frame_drawn;
int ff6_gl_frame_drawn(void) {
    const int drawn = g_frame_drawn;
    g_frame_drawn = 0;
    return drawn;
}

/* ---- state ---------------------------------------------------------------------------------- */
static void g_AlphaFunc(void)   { glAlphaFunc(E(0), F(1)); RET(0, 2); }
static void g_BlendFunc(void)   { glBlendFunc(E(0), E(1)); RET(0, 2); }
static void g_Clear(void)       { g_frame_drawn = 1; glClear((GLbitfield)A32(0)); RET(0, 1); }
static void g_ClearColor(void)  { glClearColor(F(0), F(1), F(2), F(3)); RET(0, 4); }
static void g_ClearDepth(void)  { glClearDepth(D(0)); RET(0, 2); }
static void g_ColorMask(void)   { glColorMask(A32(0) & 0xFF, A32(1) & 0xFF, A32(2) & 0xFF, A32(3) & 0xFF); RET(0, 4); }
static void g_CullFace(void)    { glCullFace(E(0)); RET(0, 1); }
static void g_DepthFunc(void)   { glDepthFunc(E(0)); RET(0, 1); }
static void g_DepthMask(void)   { glDepthMask(A32(0) & 0xFF); RET(0, 1); }
static void g_Disable(void)     { glDisable(E(0)); RET(0, 1); }
static void g_Enable(void)      { glEnable(E(0)); RET(0, 1); }
static void g_FrontFace(void)   { glFrontFace(E(0)); RET(0, 1); }
static void g_Hint(void)        { glHint(E(0), E(1)); RET(0, 2); }
static void g_Scissor(void)     { glScissor(I(0), I(1), I(2), I(3)); RET(0, 4); }
static void g_ShadeModel(void)  { glShadeModel(E(0)); RET(0, 1); }

/* The HUD's quads reuse the field projection, then its text installs a projection in pixels
 * of the stock viewport. Restore the stock projection as soon as the HUD switches viewports. */
static void restore_hud_projection(void) {
    GLfloat projection[16];
    double span = 480.0 + 2.0 * g_camera_margin;
    glGetFloatv(GL_PROJECTION_MATRIX, projection);
    if (fabs(projection[0] - 2.0 / span) > 0.00001 ||
        fabs(projection[12] + 480.0 / span) > 0.00001) return;

    GLint mode;
    glGetIntegerv(GL_MATRIX_MODE, &mode);
    glMatrixMode(GL_PROJECTION);
    glTranslatef((GLfloat)-g_camera_margin, 0, 0);
    glScalef((GLfloat)(span / 480.0), 1, 1);
    glMatrixMode((GLenum)mode);
}

static void g_Viewport(void) {
    int x = I(0), y = I(1), width = I(2), height = I(3);
    const int widescreen = widescreen_on();
    if (g_camera_margin > 0 && g_cur_func != SCENE_RENDERER && width < g_camera_width)
        restore_hud_projection();
    g_camera_margin = 0;
    int window_width = (int)MEM32(0x01CB48E8u);
    int window_height = (int)MEM32(0x01CB48ECu);
    if (widescreen && g_cur_func == SCENE_RENDERER && y == 0 && height == window_height && height > 0 &&
        window_width * 2 > height * 3 && ff6_companion_play_seconds() > 0 &&
        !ff6_companion_menu_open() && !ff6_continue_prompt_open() && !ff6_companion_in_battle()) {
        x = 0;
        width = window_width;
        g_camera_margin = (width * 320.0 / height - 480.0) / 2.0;
        g_camera_width = width;
        g_camera_height = height;
        g_wide_frame = 1;
    }
    g_vp[0] = x; g_vp[1] = y; g_vp[2] = width; g_vp[3] = height;
    glViewport(x, y, width, height);
    RET(0, 4);
}
static void g_PushAttrib(void)  { glPushAttrib((GLbitfield)A32(0)); RET(0, 1); }
static void g_PopAttrib(void)   { glPopAttrib(); RET(0, 0); }
static void g_PushClientAttrib(void) { glPushClientAttrib((GLbitfield)A32(0)); RET(0, 1); }
static void g_PopClientAttrib(void)  { glPopClientAttrib(); RET(0, 0); }
static void g_PixelStorei(void)      { glPixelStorei(E(0), I(1)); RET(0, 2); }
static void g_PixelTransferf(void)   { glPixelTransferf(E(0), F(1)); RET(0, 2); }

/* ---- fog, lights, materials ------------------------------------------------------------------ */
static void g_Fogf(void)        { glFogf(E(0), F(1)); RET(0, 2); }
static void g_Fogfv(void)       { glFogfv(E(0), P(1)); RET(0, 2); }
static void g_LightModelf(void) { glLightModelf(E(0), F(1)); RET(0, 2); }
static void g_Lightfv(void)     { glLightfv(E(0), E(1), P(2)); RET(0, 3); }
static void g_Materialf(void)   { glMaterialf(E(0), E(1), F(2)); RET(0, 3); }
static void g_Materialfv(void)  { glMaterialfv(E(0), E(1), P(2)); RET(0, 3); }

/* ---- matrices ------------------------------------------------------------------------------- */
static void g_MatrixMode(void)   { glMatrixMode(E(0)); RET(0, 1); }
static void g_LoadIdentity(void) { glLoadIdentity(); RET(0, 0); }
/* The world map's perspective comes as a matrix made for the 3:2 viewport. On the wider viewport,
 * narrow its x scale by the same ratio: the vertical view and the proportions stay, and the sides
 * show more of the map instead of stretching it. */
static const GLfloat *wide_perspective(const GLfloat *m, GLfloat *copy) {
    if (g_camera_margin <= 0 || m[3] != 0 || m[7] != 0 || m[11] != -1 || m[15] != 0) return m;
    GLint mode;
    glGetIntegerv(GL_MATRIX_MODE, &mode);
    if (mode != GL_PROJECTION) return m;
    memcpy(copy, m, 16 * sizeof *copy);
    const GLfloat ratio = (GLfloat)(480.0 / (480.0 + 2.0 * g_camera_margin));
    copy[0] *= ratio;
    copy[4] *= ratio;
    copy[8] *= ratio;
    copy[12] *= ratio;
    return copy;
}
static void g_LoadMatrixf(void)  { GLfloat m[16]; glLoadMatrixf(wide_perspective(P(0), m)); RET(0, 1); }
static void g_MultMatrixf(void)  { GLfloat m[16]; glMultMatrixf(wide_perspective(P(0), m)); RET(0, 1); }
static void g_PushMatrix(void)   { glPushMatrix(); RET(0, 0); }
static void g_PopMatrix(void)    { glPopMatrix(); RET(0, 0); }
static void g_Ortho(void) {
    double left = D(0), right = D(2), bottom = D(4), top = D(6);
    if (g_camera_margin > 0 && left == 0 && right == 480 &&
        ((bottom == 320 && top == 0) || (bottom == 0 && top == 320))) {
        left -= g_camera_margin;
        right += g_camera_margin;
    }
    glOrtho(left, right, bottom, top, D(8), D(10));
    RET(0, 12);
}
static void g_Rotatef(void)      { glRotatef(F(0), F(1), F(2), F(3)); RET(0, 4); }
static void g_Scalef(void)       { glScalef(F(0), F(1), F(2)); RET(0, 3); }
static void g_Translatef(void)   { glTranslatef(F(0), F(1), F(2)); RET(0, 3); }

/* ---- client arrays -------------------------------------------------------------------------- */
static void g_EnableClientState(void)  { glEnableClientState(E(0)); RET(0, 1); }
static void g_DisableClientState(void) { glDisableClientState(E(0)); RET(0, 1); }
/* The game's vertex array, for widen_overlay. */
static struct { GLint size; GLenum type; GLsizei stride; void *data; } g_vertices;
static void g_VertexPointer(void) {
    g_vertices.size = I(0);
    g_vertices.type = E(1);
    g_vertices.stride = I(2);
    g_vertices.data = A32(3) ? P(3) : NULL;
    glVertexPointer(I(0), E(1), I(2), P(3));
    RET(0, 4);
}
static void g_ColorPointer(void)    { glColorPointer(I(0), E(1), I(2), P(3)); RET(0, 4); }
static void g_TexCoordPointer(void) { glTexCoordPointer(I(0), E(1), I(2), P(3)); RET(0, 4); }
static void g_NormalPointer(void)   { glNormalPointer(E(0), I(1), P(2)); RET(0, 3); }
/* Widescreen: a quad over the whole stock 480x320 field view, drawn in screen space, is the
 * screen's fade (or another full-screen overlay). Stretch it over the wide view so the sides fade
 * with the middle. Its vertices are changed in place for the draw and put back after it, since gl4es
 * reads client arrays during the call. FF6_WIDE_OVERLAYS=0 leaves them as they are;
 * FF6_LOG_OVERLAYS=1 logs the first wide quads that do not qualify. */
static int near(float v, float target) { return fabsf(v - target) <= 1.0f; }

static int widen_overlay(GLint first, GLsizei count, float *saved) {
    static int on = -1, log_misses;
    if (on < 0) {
        const char *setting = getenv("FF6_WIDE_OVERLAYS"), *log = getenv("FF6_LOG_OVERLAYS");
        on = !(setting && !strcmp(setting, "0"));
        log_misses = log && !strcmp(log, "1") ? 8 : 0;
    }
    if (!on || g_camera_margin <= 0 || count < 3 || count > 6 || first < 0 || !g_vertices.data ||
        g_vertices.type != GL_FLOAT || g_vertices.size < 2) return 0;
    const GLsizei stride = g_vertices.stride ? g_vertices.stride : g_vertices.size * (GLsizei)sizeof(float);
    char *base = (char *)g_vertices.data + (size_t)first * stride;
    float min_x = 1e9f, max_x = -1e9f, min_y = 1e9f, max_y = -1e9f;
    int corners = 1;                                          /* only the screen's corners */
    for (GLsizei i = 0; i < count; i++) {
        const float *v = (const float *)(base + (size_t)i * stride);
        if (!(near(v[0], 0) || near(v[0], 480)) || !(near(v[1], 0) || near(v[1], 320))) corners = 0;
        min_x = fminf(min_x, v[0]); max_x = fmaxf(max_x, v[0]);
        min_y = fminf(min_y, v[1]); max_y = fmaxf(max_y, v[1]);
    }
    if (!corners || !near(min_x, 0) || !near(max_x, 480) || !near(min_y, 0) || !near(max_y, 320)) {
        if (log_misses > 0 && max_x - min_x >= 400) {
            log_misses--;
            ff6_log("widescreen: wide quad not widened: x %.1f..%.1f y %.1f..%.1f (%d vertices)",
                    min_x, max_x, min_y, max_y, (int)count);
        }
        return 0;
    }
    GLfloat m[16];
    glGetFloatv(GL_PROJECTION_MATRIX, m);                    /* the widened field projection */
    const double span = 480.0 + 2.0 * g_camera_margin;
    if (fabs(m[0] - 2.0 / span) > 0.00001 || fabs(m[12] + 480.0 / span) > 0.00001) return 0;
    glGetFloatv(GL_MODELVIEW_MATRIX, m);                     /* in screen space */
    static const GLfloat identity[16] = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    for (int i = 0; i < 16; i++) if (fabsf(m[i] - identity[i]) > 0.0001f) return 0;
    static int logged;
    if (!logged++) ff6_log("widescreen: full-screen overlays cover the wide view");
    for (GLsizei i = 0; i < count; i++) {
        float *v = (float *)(base + (size_t)i * stride);
        saved[i] = v[0];
        v[0] = v[0] < 240 ? v[0] - (float)g_camera_margin : v[0] + (float)g_camera_margin;
    }
    return 1;
}

/* The Auto-Dash icon in the field's bottom-right corner (a short B press toggles Auto-Dash) is only
 * shown for DASH_SHOW_MS after a change, not all the time. The setting is the byte DASH_FLAG (1: on),
 * kept by the icon's UI module (0x0056BE90, the icon's tap callback, sets it); DASH_UI holds the icon
 * (a cUiFlbFieldDashoes) while it exists. While Auto-Dash is on the icon also plays its running
 * animation (NULL_Ico_Dashoes_01, a nested clip), so hiding single sprite draws is not enough: the
 * icon's draw switch is turned off instead. That is the byte UI_DRAWN of the cUiFlb object, which its
 * Draw (0x005AD330, vtable slot 0x24) tests first; the game's own show/hide (0x0056BEA0/0x0056BF10)
 * opens and closes the icon instead and also turns its input off, which would stop the B press from
 * toggling Auto-Dash. The switch is set after the field frame's own show/hide (DASH_UPDATE, called at
 * DASH_UPDATE_CALL after the icon is created), so a new icon is never drawn before it is hidden.
 * FF6_DASH_ICON=1 keeps the stock icon. */
#define DASH_UPDATE_CALL 0x0082932Du
#define DASH_UPDATE 0x0056C0A0u
#define FLB_SPRITE_DRAW 0x0055E220u
#define DASH_FLAG 0x0132D210u
#define DASH_UI 0x0132D20Cu
#define DASH_UI_VTABLE 0x01288B18u
#define UI_DRAWN 0xF8u
#define DASH_SHOW_MS 5000
static int g_dash_last = -1;
static uint64_t g_dash_until;
static uint32_t g_dash_hidden;              /* the icon whose draw switch this turned off */

static uint64_t now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t)t.tv_sec * 1000u + (uint64_t)t.tv_nsec / 1000000u;
}

static uint32_t dash_ui(void) {
    static uint32_t lo, hi;
    if (!hi) guest_alloc_arena(&lo, &hi);
    const uint32_t ui = MEM32(DASH_UI);
    return ui >= lo && ui + UI_DRAWN + 1 <= hi && MEM32(ui) == DASH_UI_VTABLE ? ui : 0;
}

static int dash_icon_stock(void) {
    static int stock = -1;
    if (stock < 0) {
        const char *setting = getenv("FF6_DASH_ICON");
        stock = setting && !strcmp(setting, "1");
    }
    return stock;
}

/* Each field frame, after the game's show/hide: a change of the setting while the icon exists shows
 * it for a while (its first value, a loaded game's, does not); otherwise it is not drawn. A draw
 * switch the game turned off itself is left to the game. */
static void dash_icon_update(void) {
    recomp_lookup(DASH_UPDATE)();
    const uint32_t ui = dash_ui();
    if (!ui) {
        g_dash_last = -1;
        g_dash_hidden = 0;
        return;
    }
    const int on = MEM8(DASH_FLAG) != 0;
    if (g_dash_last >= 0 && on != g_dash_last) {
        g_dash_until = now_ms() + DASH_SHOW_MS;
        ff6_log("Auto-Dash %s: icon shown for %d s", on ? "on" : "off", DASH_SHOW_MS / 1000);
    }
    g_dash_last = on;
    const int hide = !dash_icon_stock() && now_ms() >= g_dash_until;
    if (hide && MEM8(ui + UI_DRAWN)) {
        MEM8(ui + UI_DRAWN) = 0;
        g_dash_hidden = ui;
    } else if (!hide && g_dash_hidden == ui) {
        MEM8(ui + UI_DRAWN) = 1;
        g_dash_hidden = 0;
    }
}

void ff6_gl_install_dash_icon(void) {
    ff6_callsite_install(DASH_UPDATE_CALL, dash_icon_update);
}

/* 1: this FLB sprite draw is the dash icon's while hidden (a fallback: with its draw switch off,
 * the icon draws nothing; 28 dwords up the guest stack is where its draws have the icon). */
static int dash_icon_hidden(void) {
    const uint32_t ui = g_dash_hidden;
    if (!ui || ui != dash_ui()) return 0;
    for (uint32_t i = 0; i < 64; i++)
        if (MEM32(g_esp + 4 * i) == ui) return 1;
    return 0;
}

/* Widescreen: the screen fade (drawn by 0x0043D2A0, a plain quad over all of 0..480 x 0..320) can
 * come after the HUD has set the 3:2 viewport again, so in a wide frame it darkened only the
 * middle: a black 3:2 box over the scene in scene changes, with the sides still lit. In a frame
 * whose scene was wide, an untextured quad that covers the whole 3:2 view is drawn over the whole
 * window instead (one color, so stretching it changes nothing). 1: the viewport was changed. */
static int cover_wide_frame(GLint first, GLsizei count) {
    if (!g_wide_frame || g_camera_margin > 0 || count < 3 || count > 6 || first < 0 || !g_vertices.data ||
        g_vertices.type != GL_FLOAT || g_vertices.size < 2 || glIsEnabled(GL_TEXTURE_2D)) return 0;
    const int window_width = (int)MEM32(0x01CB48E8u), window_height = (int)MEM32(0x01CB48ECu);
    if (g_vp[0] <= 0 || g_vp[1] != 0 || g_vp[2] >= window_width || g_vp[3] != window_height) return 0;
    const GLsizei stride = g_vertices.stride ? g_vertices.stride : g_vertices.size * (GLsizei)sizeof(float);
    float bounds[4] = {1e9f, -1e9f, 1e9f, -1e9f}, ndc[4];
    for (GLsizei i = 0; i < count; i++) {
        const float *v = (const float *)((char *)g_vertices.data + (size_t)(first + i) * stride);
        bounds[0] = fminf(bounds[0], v[0]); bounds[1] = fmaxf(bounds[1], v[0]);
        bounds[2] = fminf(bounds[2], v[1]); bounds[3] = fmaxf(bounds[3], v[1]);
    }
    if (!quad_ndc(bounds, ndc) || ndc[0] > -0.99f || ndc[1] < 0.99f || ndc[2] > -0.99f || ndc[3] < 0.99f) return 0;
    static int logged;
    if (!logged++) ff6_log("widescreen: screen fades cover the wide view");
    glViewport(0, 0, window_width, window_height);
    return 1;
}

static void g_DrawArrays(void) {
    GLenum mode = E(0);
    GLint first = I(1);
    GLsizei count = I(2);
    float saved[6];
    g_frame_drawn = 1;
    if (g_cur_func == FLB_SPRITE_DRAW && dash_icon_hidden()) {
        RET(0, 3);
        return;
    }
    int widened = widen_overlay(first, count, saved);
    int covered = !widened && cover_wide_frame(first, count);
    glDrawArrays(mode, first, count);
    if (covered) glViewport(g_vp[0], g_vp[1], g_vp[2], g_vp[3]);
    if (widened) {
        const GLsizei stride = g_vertices.stride ? g_vertices.stride : g_vertices.size * (GLsizei)sizeof(float);
        char *base = (char *)g_vertices.data + (size_t)first * stride;
        for (GLsizei i = 0; i < count; i++) ((float *)(base + (size_t)i * stride))[0] = saved[i];
    }
    RET(0, 3);
}

/* ---- immediate mode and display lists (ftgl.dll) -------------------------------------------- */
static void g_Begin(void)       { g_frame_drawn = 1; glBegin(E(0)); RET(0, 1); }
static void g_End(void)         { glEnd(); RET(0, 0); }
static void g_Color4f(void)     { glColor4f(F(0), F(1), F(2), F(3)); RET(0, 4); }
static void g_TexCoord2f(void)  { glTexCoord2f(F(0), F(1)); RET(0, 2); }
static void g_Vertex2f(void)    { glVertex2f(F(0), F(1)); RET(0, 2); }
static void g_Vertex3f(void)    { glVertex3f(F(0), F(1), F(2)); RET(0, 3); }
static void g_Normal3f(void)    { glNormal3f(F(0), F(1), F(2)); RET(0, 3); }
static void g_Normal3d(void)    { glNormal3d(D(0), D(2), D(4)); RET(0, 6); }
static void g_Normal3dv(void)   { glNormal3dv(P(0)); RET(0, 1); }
static void g_GenLists(void)    { RET(glGenLists(I(0)), 1); }
static void g_NewList(void)     { glNewList((GLuint)A32(0), E(1)); RET(0, 2); }
static void g_EndList(void)     { glEndList(); RET(0, 0); }
static void g_CallList(void)    { g_frame_drawn = 1; glCallList((GLuint)A32(0)); RET(0, 1); }
static void g_DeleteLists(void) { glDeleteLists((GLuint)A32(0), I(1)); RET(0, 2); }
static void g_Bitmap(void)      { g_frame_drawn = 1; glBitmap(I(0), I(1), F(2), F(3), F(4), F(5), P(6)); RET(0, 7); }
static void g_DrawPixels(void)  { g_frame_drawn = 1; glDrawPixels(I(0), I(1), E(2), E(3), P(4)); RET(0, 5); }

/* ---- textures ------------------------------------------------------------------------------- */
static void g_GenTextures(void)    { glGenTextures(I(0), P(1)); RET(0, 2); }
static void g_DeleteTextures(void) { glDeleteTextures(I(0), P(1)); RET(0, 2); }
static void g_BindTexture(void)    { glBindTexture(E(0), (GLuint)A32(1)); RET(0, 2); }
static void g_TexEnvf(void)        { glTexEnvf(E(0), E(1), F(2)); RET(0, 3); }
static void g_TexParameterf(void)  { glTexParameterf(E(0), E(1), F(2)); RET(0, 3); }
static void g_TexParameteri(void)  { glTexParameteri(E(0), E(1), I(2)); RET(0, 3); }
static void g_TexImage2D(void) {
    ff6_yield_machine();                    /* uploads cluster in scene changes: long frames */
    glTexImage2D(E(0), I(1), I(2), I(3), I(4), I(5), E(6), E(7), A32(8) ? P(8) : NULL);
    RET(0, 9);
}
static void g_TexSubImage2D(void) {
    ff6_yield_machine();
    glTexSubImage2D(E(0), I(1), I(2), I(3), I(4), I(5), E(6), E(7), P(8));
    RET(0, 9);
}
static void g_ActiveTexture(void) { glActiveTexture(E(0)); RET(0, 1); }
static void g_CompressedTexImage2D(void) {
    ff6_yield_machine();
    glCompressedTexImage2D(E(0), I(1), E(2), I(3), I(4), I(5), I(6), P(7));
    RET(0, 8);
}

/* ---- widescreen's 3:2 screens ------------------------------------------------------------------ */
/* The title, menus, battles and the Continue prompt keep their 3:2 layout: their art ends there.
 * With Widescreen on, the bars beside them show the picture itself, scaled to cover the window,
 * blurred and dimmed, so the whole screen is used and nothing is stretched. At each frame's end
 * (before the swap) the 3:2 picture is copied to a texture and halved FILL_LEVELS - 1 times (each
 * step a 2x2 average); the smallest is drawn over the bars with linear filtering. The 3:2 area
 * itself is not touched. Frames whose scene was wide (the field, the world map) are skipped. */
#define FILL_LEVELS 6
#define FILL_DIM 0.42f
static GLuint g_fill_tex[FILL_LEVELS], g_fill_fbo[FILL_LEVELS];
static int g_fill_w, g_fill_h, g_fill_failed;

static void fill_release(void) {
    glDeleteFramebuffers(FILL_LEVELS, g_fill_fbo);
    glDeleteTextures(FILL_LEVELS, g_fill_tex);
    memset(g_fill_fbo, 0, sizeof g_fill_fbo);
    memset(g_fill_tex, 0, sizeof g_fill_tex);
    g_fill_w = g_fill_h = 0;
}

/* Textures (and framebuffers for all but the first) for a w x h picture. 0 on success. */
static int fill_create(int w, int h) {
    fill_release();
    glGenTextures(FILL_LEVELS, g_fill_tex);
    glGenFramebuffers(FILL_LEVELS, g_fill_fbo);
    for (int i = 0; i < FILL_LEVELS; i++) {
        int lw = w >> i > 0 ? w >> i : 1, lh = h >> i > 0 ? h >> i : 1;
        glBindTexture(GL_TEXTURE_2D, g_fill_tex[i]);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        /* The first takes the copy: the window has no alpha, and GLES copies only to formats
         * whose components the framebuffer has. */
        const GLenum format = i ? GL_RGBA : GL_RGB;
        glTexImage2D(GL_TEXTURE_2D, 0, (GLint)format, lw, lh, 0, format, GL_UNSIGNED_BYTE, NULL);
        if (!i) continue;
        glBindFramebuffer(GL_FRAMEBUFFER, g_fill_fbo[i]);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, g_fill_tex[i], 0);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
            ff6_log("widescreen: side fill unavailable (framebuffer %dx%d incomplete)", lw, lh);
            return -1;
        }
    }
    g_fill_w = w;
    g_fill_h = h;
    ff6_log("widescreen: 3:2 screens get a blurred side fill (%dx%d picture)", w, h);
    return 0;
}

static void fill_quad(float u0, float v0, float u1, float v1) {
    const GLfloat corners[8] = {-1, -1, 1, -1, -1, 1, 1, 1};
    const GLfloat uv[8] = {u0, v0, u1, v0, u0, v1, u1, v1};
    glVertexPointer(2, GL_FLOAT, 0, corners);
    glTexCoordPointer(2, GL_FLOAT, 0, uv);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
}

void ff6_gl_side_fill(int shown) {
    const int wide = g_wide_frame;
    g_wide_frame = 0;                                       /* the frame ends here */
    if (!shown || !widescreen_on() || wide || g_fill_failed) return;
    const int window_width = (int)MEM32(0x01CB48E8u), window_height = (int)MEM32(0x01CB48ECu);
    const int w = window_height * 3 / 2, x0 = (window_width - w) / 2;
    if (window_height <= 0 || x0 < 2) return;              /* not wider than 3:2 */

    GLint framebuffer = 0, active = GL_TEXTURE0, client_active = GL_TEXTURE0, texture = 0;
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &framebuffer);
    glGetIntegerv(GL_ACTIVE_TEXTURE, &active);
    glGetIntegerv(GL_CLIENT_ACTIVE_TEXTURE, &client_active);
    glActiveTexture(GL_TEXTURE0);
    glClientActiveTexture(GL_TEXTURE0);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &texture);
    glPushAttrib(GL_ALL_ATTRIB_BITS);
    glPushClientAttrib(GL_CLIENT_ALL_ATTRIB_BITS);
    static const GLenum stacks[3] = {GL_PROJECTION, GL_MODELVIEW, GL_TEXTURE};
    GLint matrix_mode;
    glGetIntegerv(GL_MATRIX_MODE, &matrix_mode);
    for (int i = 0; i < 3; i++) { glMatrixMode(stacks[i]); glPushMatrix(); glLoadIdentity(); }

    if ((g_fill_w != w || g_fill_h != window_height) && fill_create(w, window_height) != 0) {
        g_fill_failed = 1;
        fill_release();
    } else {
        static const GLenum off[] = {GL_BLEND, GL_ALPHA_TEST, GL_DEPTH_TEST, GL_STENCIL_TEST, GL_CULL_FACE,
                                     GL_LIGHTING, GL_FOG, GL_SCISSOR_TEST, GL_COLOR_MATERIAL};
        for (unsigned i = 0; i < sizeof off / sizeof *off; i++) glDisable(off[i]);
        glActiveTexture(GL_TEXTURE1);
        glDisable(GL_TEXTURE_2D);
        glActiveTexture(GL_TEXTURE0);
        glEnable(GL_TEXTURE_2D);
        glTexEnvi(GL_TEXTURE_ENV, GL_TEXTURE_ENV_MODE, GL_MODULATE);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        glDisableClientState(GL_COLOR_ARRAY);
        glDisableClientState(GL_NORMAL_ARRAY);
        glEnableClientState(GL_VERTEX_ARRAY);
        glEnableClientState(GL_TEXTURE_COORD_ARRAY);

        glBindTexture(GL_TEXTURE_2D, g_fill_tex[0]);
        glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, x0, 0, w, window_height);
        glColor4f(1, 1, 1, 1);
        for (int i = 1; i < FILL_LEVELS; i++) {
            glBindFramebuffer(GL_FRAMEBUFFER, g_fill_fbo[i]);
            glViewport(0, 0, w >> i > 0 ? w >> i : 1, window_height >> i > 0 ? window_height >> i : 1);
            glBindTexture(GL_TEXTURE_2D, g_fill_tex[i - 1]);
            fill_quad(0, 0, 1, 1);
        }
        glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)framebuffer);
        glViewport(0, 0, window_width, window_height);
        glBindTexture(GL_TEXTURE_2D, g_fill_tex[FILL_LEVELS - 1]);
        glColor4f(FILL_DIM, FILL_DIM, FILL_DIM, 1);
        /* The picture scaled to the window's width covers it; only its middle rows are seen. */
        const float half = (float)w / (float)window_width / 2;
        glEnable(GL_SCISSOR_TEST);
        glScissor(0, 0, x0, window_height);
        fill_quad(0, 0.5f - half, 1, 0.5f + half);
        glScissor(x0 + w, 0, window_width - x0 - w, window_height);
        fill_quad(0, 0.5f - half, 1, 0.5f + half);
    }

    for (int i = 2; i >= 0; i--) { glMatrixMode(stacks[i]); glPopMatrix(); }
    glMatrixMode((GLenum)matrix_mode);
    glPopClientAttrib();
    glPopAttrib();
    glBindFramebuffer(GL_FRAMEBUFFER, (GLuint)framebuffer);
    glBindTexture(GL_TEXTURE_2D, (GLuint)texture);
    glClientActiveTexture((GLenum)client_active);
    glActiveTexture((GLenum)active);
}

/* ---- queries -------------------------------------------------------------------------------- */
static void g_GetFloatv(void)   { glGetFloatv(E(0), P(1)); RET(0, 2); }
static void g_GetIntegerv(void) { glGetIntegerv(E(0), P(1)); RET(0, 2); }

/* glGetString: gl4es's strings live in host memory; the game gets guest copies, made once each. */
static void g_GetString(void) {
    static struct { GLenum name; char *copy; } cache[8];
    GLenum name = E(0);
    for (int i = 0; i < 8; i++) if (cache[i].copy && cache[i].name == name) { RETP(cache[i].copy, 1); return; }
    const char *s = (const char *)glGetString(name);
    if (!s) { RET(0, 1); return; }
    size_t n = strlen(s) + 1;
    char *g = guest_malloc(n);
    memcpy(g, s, n);
    for (int i = 0; i < 8; i++) if (!cache[i].copy) { cache[i].name = name; cache[i].copy = g; break; }
    if (name == GL_VERSION || name == GL_RENDERER) ff6_log("glGetString(0x%04X) = %s", name, s);
    RETP(g, 1);
}

/* ---- glew32.dll ----------------------------------------------------------------------------- */
static void w_glewInit(void) { RET(0 /* GLEW_OK */, 0); }

const win32hle_shim ff6_opengl32[] = {
    { "glAlphaFunc", g_AlphaFunc }, { "glBlendFunc", g_BlendFunc }, { "glClear", g_Clear },
    { "glClearColor", g_ClearColor }, { "glClearDepth", g_ClearDepth }, { "glColorMask", g_ColorMask },
    { "glCullFace", g_CullFace }, { "glDepthFunc", g_DepthFunc }, { "glDepthMask", g_DepthMask },
    { "glDisable", g_Disable }, { "glEnable", g_Enable }, { "glFrontFace", g_FrontFace },
    { "glHint", g_Hint }, { "glScissor", g_Scissor }, { "glShadeModel", g_ShadeModel },
    { "glViewport", g_Viewport }, { "glPushAttrib", g_PushAttrib }, { "glPopAttrib", g_PopAttrib },
    { "glPushClientAttrib", g_PushClientAttrib }, { "glPopClientAttrib", g_PopClientAttrib },
    { "glPixelStorei", g_PixelStorei }, { "glPixelTransferf", g_PixelTransferf },
    { "glFogf", g_Fogf }, { "glFogfv", g_Fogfv }, { "glLightModelf", g_LightModelf },
    { "glLightfv", g_Lightfv }, { "glMaterialf", g_Materialf }, { "glMaterialfv", g_Materialfv },
    { "glMatrixMode", g_MatrixMode }, { "glLoadIdentity", g_LoadIdentity },
    { "glLoadMatrixf", g_LoadMatrixf }, { "glMultMatrixf", g_MultMatrixf },
    { "glPushMatrix", g_PushMatrix }, { "glPopMatrix", g_PopMatrix }, { "glOrtho", g_Ortho },
    { "glRotatef", g_Rotatef }, { "glScalef", g_Scalef }, { "glTranslatef", g_Translatef },
    { "glEnableClientState", g_EnableClientState }, { "glDisableClientState", g_DisableClientState },
    { "glVertexPointer", g_VertexPointer }, { "glColorPointer", g_ColorPointer },
    { "glTexCoordPointer", g_TexCoordPointer }, { "glNormalPointer", g_NormalPointer },
    { "glDrawArrays", g_DrawArrays },
    { "glBegin", g_Begin }, { "glEnd", g_End }, { "glColor4f", g_Color4f },
    { "glTexCoord2f", g_TexCoord2f }, { "glVertex2f", g_Vertex2f }, { "glVertex3f", g_Vertex3f },
    { "glNormal3f", g_Normal3f }, { "glNormal3d", g_Normal3d }, { "glNormal3dv", g_Normal3dv },
    { "glGenLists", g_GenLists }, { "glNewList", g_NewList }, { "glEndList", g_EndList },
    { "glCallList", g_CallList }, { "glDeleteLists", g_DeleteLists },
    { "glBitmap", g_Bitmap }, { "glDrawPixels", g_DrawPixels },
    { "glGenTextures", g_GenTextures }, { "glDeleteTextures", g_DeleteTextures },
    { "glBindTexture", g_BindTexture }, { "glTexEnvf", g_TexEnvf },
    { "glTexParameterf", g_TexParameterf }, { "glTexParameteri", g_TexParameteri },
    { "glTexImage2D", g_TexImage2D }, { "glTexSubImage2D", g_TexSubImage2D },
    { "glActiveTexture", g_ActiveTexture }, { "glCompressedTexImage2D", g_CompressedTexImage2D },
    { "glGetFloatv", g_GetFloatv }, { "glGetIntegerv", g_GetIntegerv }, { "glGetString", g_GetString },
    { "_glewInit@0", w_glewInit },
    { 0, 0 }
};
