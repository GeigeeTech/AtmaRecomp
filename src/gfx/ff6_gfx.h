/*
 * ff6_gfx.h - the display host (src/gfx): gl4es set-up and frame presentation, used by the SDL2
 * shims (src/hle/ff6_sdl2.c).
 */
#pragma once

/* Once, with the GLES context SDL created current: load GLES, start gl4es. fbsize reports the
 * window's drawable size (gl4es's default framebuffer). 0 on success. */
int ff6_gl_init(void (*fbsize)(int *w, int *h));

/* Before each SDL_GL_SwapWindow. */
void ff6_gl_pre_swap(void);
