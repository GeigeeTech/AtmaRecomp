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

#define SCENE_RENDERER 0x0045F030u
#define DRAW_MAP_TILES 0x00449430u

/* The field tile renderer submits 16 columns of 32 scene units, including its scroll buffer.
 * Ask it for neighboring columns when the wider camera sees beyond that buffer. The scissor
 * keeps the extra draws from blending over tiles already drawn by the original call. */
static void draw_wide_map_tiles(void) {
    enum { ARG_COUNT = 21, PIXEL_SCROLL_X = 10, MAP_COLUMN = 12, TILE_WIDTH = 32, TILE_COLUMNS = 16 };
    if (g_camera_margin > 0) {
        uint32_t args[ARG_COUNT];
        for (int i = 0; i < ARG_COUNT; ++i) args[i] = A32(i);
        const int offset = (int)args[PIXEL_SCROLL_X];
        const double scale = g_camera_height / 320.0;
        const int left = (int)((g_camera_margin - offset) * scale + 0.5);
        const int right = (int)((g_camera_margin - offset + TILE_COLUMNS * TILE_WIDTH) * scale + 0.5);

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

/* ---- state ---------------------------------------------------------------------------------- */
static void g_AlphaFunc(void)   { glAlphaFunc(E(0), F(1)); RET(0, 2); }
static void g_BlendFunc(void)   { glBlendFunc(E(0), E(1)); RET(0, 2); }
static void g_Clear(void)       { glClear((GLbitfield)A32(0)); RET(0, 1); }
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
    static int widescreen = -1;
    if (widescreen < 0) {
        const char *setting = getenv("FF6_WIDESCREEN");
        widescreen = setting && !strcmp(setting, "1");
    }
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
    }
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
static void g_LoadMatrixf(void)  { glLoadMatrixf(P(0)); RET(0, 1); }
static void g_MultMatrixf(void)  { glMultMatrixf(P(0)); RET(0, 1); }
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
static void g_VertexPointer(void)   { glVertexPointer(I(0), E(1), I(2), P(3)); RET(0, 4); }
static void g_ColorPointer(void)    { glColorPointer(I(0), E(1), I(2), P(3)); RET(0, 4); }
static void g_TexCoordPointer(void) { glTexCoordPointer(I(0), E(1), I(2), P(3)); RET(0, 4); }
static void g_NormalPointer(void)   { glNormalPointer(E(0), I(1), P(2)); RET(0, 3); }
static void g_DrawArrays(void)      { glDrawArrays(E(0), I(1), I(2)); RET(0, 3); }

/* ---- immediate mode and display lists (ftgl.dll) -------------------------------------------- */
static void g_Begin(void)       { glBegin(E(0)); RET(0, 1); }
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
static void g_CallList(void)    { glCallList((GLuint)A32(0)); RET(0, 1); }
static void g_DeleteLists(void) { glDeleteLists((GLuint)A32(0), I(1)); RET(0, 2); }
static void g_Bitmap(void)      { glBitmap(I(0), I(1), F(2), F(3), F(4), F(5), P(6)); RET(0, 7); }
static void g_DrawPixels(void)  { glDrawPixels(I(0), I(1), E(2), E(3), P(4)); RET(0, 5); }

/* ---- textures ------------------------------------------------------------------------------- */
static void g_GenTextures(void)    { glGenTextures(I(0), P(1)); RET(0, 2); }
static void g_DeleteTextures(void) { glDeleteTextures(I(0), P(1)); RET(0, 2); }
static void g_BindTexture(void)    { glBindTexture(E(0), (GLuint)A32(1)); RET(0, 2); }
static void g_TexEnvf(void)        { glTexEnvf(E(0), E(1), F(2)); RET(0, 3); }
static void g_TexParameterf(void)  { glTexParameterf(E(0), E(1), F(2)); RET(0, 3); }
static void g_TexParameteri(void)  { glTexParameteri(E(0), E(1), I(2)); RET(0, 3); }
static void g_TexImage2D(void) {
    glTexImage2D(E(0), I(1), I(2), I(3), I(4), I(5), E(6), E(7), A32(8) ? P(8) : NULL);
    RET(0, 9);
}
static void g_TexSubImage2D(void) {
    glTexSubImage2D(E(0), I(1), I(2), I(3), I(4), I(5), E(6), E(7), P(8));
    RET(0, 9);
}
static void g_ActiveTexture(void) { glActiveTexture(E(0)); RET(0, 1); }
static void g_CompressedTexImage2D(void) {
    glCompressedTexImage2D(E(0), I(1), E(2), I(3), I(4), I(5), I(6), P(7));
    RET(0, 8);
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
