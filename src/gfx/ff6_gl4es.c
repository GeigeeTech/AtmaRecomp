/*
 * ff6_gl4es.c - the host side of FF6's OpenGL: gl4es (MIT, external/gl4es) turns the game's and
 * ftgl.dll's desktop OpenGL 1.x (immediate mode, display lists, fixed function) into GLES2 on the
 * context SDL2 creates.
 *
 * gl4es is linked statically with NO_LOADER and hidden symbols: its gl* entry points are private
 * to libff6game.so (the shims in src/hle/ff6_opengl32.c call them), and it reaches the real GLES
 * only through the lookup set here (libGLESv2 by name, then eglGetProcAddress), so neither set of
 * names can shadow the other.
 *
 * Compiled with gl4es's own definitions (CMakeLists.txt), since it reads gl4es's state.
 */
#include <dlfcn.h>
#include <stdio.h>
#include "gl4esinit.h"
#include "gl/gl4es.h"
#include "gl/texture.h"
#include "gl/raster.h"
#include "ff6_gfx.h"

static void *g_gles, *g_egl;
static void *(*g_egl_proc)(const char *);
static void (*g_fbsize)(int *, int *);

static void *gles_proc(const char *name) {
    void *p = g_gles ? dlsym(g_gles, name) : NULL;
    if (!p && g_egl_proc) p = g_egl_proc(name);
    return p;
}

static void main_fb_size(int *w, int *h) {
    *w = *h = 0;
    if (g_fbsize) g_fbsize(w, h);
}

int ff6_gl_init(void (*fbsize)(int *w, int *h)) {
    static int done;
    if (done) return 0;
    g_gles = dlopen("libGLESv2.so", RTLD_NOW | RTLD_LOCAL);
    g_egl = dlopen("libEGL.so", RTLD_NOW | RTLD_LOCAL);
    if (g_egl) g_egl_proc = (void *(*)(const char *))dlsym(g_egl, "eglGetProcAddress");
    if (!g_gles) return -1;
    g_fbsize = fbsize;
    set_getprocaddress(gles_proc);
    set_getmainfbsize(main_fb_size);
    initialize_gl4es();                 /* needs the context current: it probes the driver */
    done = 1;
    return 0;
}

/* What gl4es's own glXSwapBuffers does before presenting: upload textures still pending, end
 * an immediate-mode batch, draw queued glBitmap output. */
void ff6_gl_pre_swap(void) {
    realize_textures(0);
    if (glstate->list.active) gl4es_flush();
    if (glstate->raster.bm_drawing) bitmap_flush();
}
