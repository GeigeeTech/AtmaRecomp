/* ff6_hle.c - registration of FF6Recomp's shims, and helpers shared by them. */
#include <stdio.h>
#include <string.h>
#include "ff6_hle.h"

void ff6_hle_register(void) {
    win32hle_register(ff6_kernel32);
    win32hle_register(ff6_msvcr120);
    win32hle_register(ff6_msvcr120_ext);
    win32hle_register(ff6_msvcp120);
    win32hle_register(ff6_sdl2);
    win32hle_register(ff6_opengl32);
    win32hle_register(ff6_ole32);
    win32hle_register(ff6_debug);
    win32hle_register(ff6_steam);
}

uint64_t ff6_a64(int i) {
    return (uint64_t)A32(i) | ((uint64_t)A32(i + 1) << 32);
}

double ff6_adouble(int i) {
    uint64_t v = ff6_a64(i);
    double d;
    memcpy(&d, &v, sizeof d);
    return d;
}

int ff6_format(char *out, size_t cap, const char *fmt, uint32_t argp) {
    size_t n = 0;
    char spec[64], tmp[512];
#define EMIT(s, len) do { size_t _l = (len); for (size_t _k = 0; _k < _l; _k++, n++) if (n + 1 < cap) out[n] = (s)[_k]; } while (0)
    for (const char *p = fmt; *p; p++) {
        if (*p != '%') { EMIT(p, 1); continue; }
        const char *start = p++;
        if (*p == '%') { EMIT("%", 1); continue; }
        size_t sl = 0;
        spec[sl++] = '%';
        while (strchr("-+ #0", *p) && sl < 40) spec[sl++] = *p++;          /* flags */
        if (*p == '*') { sl += (size_t)snprintf(spec + sl, sizeof spec - sl, "%d", (int)*(uint32_t *)GPTR(argp)); argp += 4; p++; }
        else while (*p >= '0' && *p <= '9' && sl < 50) spec[sl++] = *p++;    /* width */
        if (*p == '.') {
            spec[sl++] = *p++;
            if (*p == '*') { sl += (size_t)snprintf(spec + sl, sizeof spec - sl, "%d", (int)*(uint32_t *)GPTR(argp)); argp += 4; p++; }
            else while (*p >= '0' && *p <= '9' && sl < 58) spec[sl++] = *p++;
        }
        int wide64 = 0, wide = 0;                                            /* length */
        if (*p == 'h') { p++; if (*p == 'h') p++; }
        else if (*p == 'l') { p++; if (*p == 'l') { wide64 = 1; p++; } else wide = 1; }
        else if (*p == 'I' && p[1] == '6' && p[2] == '4') { wide64 = 1; p += 3; }
        else if (*p == 'I' && p[1] == '3' && p[2] == '2') { p += 3; }
        else if (*p == 'L' || *p == 'q' || *p == 'j') { if (*p != 'L') wide64 = 1; p++; }
        else if (*p == 'z' || *p == 't') p++;
        char c = *p;
        if (!c) { EMIT(start, strlen(start)); break; }
        int len = 0;
        switch (c) {
        case 'd': case 'i': case 'u': case 'x': case 'X': case 'o':
            if (wide64) {
                uint64_t v = *(uint32_t *)GPTR(argp) | ((uint64_t)*(uint32_t *)GPTR(argp + 4) << 32); argp += 8;
                spec[sl++] = 'l'; spec[sl++] = 'l'; spec[sl++] = c; spec[sl] = 0;
                len = (c == 'd' || c == 'i') ? snprintf(tmp, sizeof tmp, spec, (long long)v) : snprintf(tmp, sizeof tmp, spec, (unsigned long long)v);
            } else {
                uint32_t v = *(uint32_t *)GPTR(argp); argp += 4;
                spec[sl++] = c; spec[sl] = 0;
                len = (c == 'd' || c == 'i') ? snprintf(tmp, sizeof tmp, spec, (int)v) : snprintf(tmp, sizeof tmp, spec, (unsigned)v);
            }
            break;
        case 'c': case 'C': {
            uint32_t v = *(uint32_t *)GPTR(argp); argp += 4;
            spec[sl++] = 'c'; spec[sl] = 0;
            len = snprintf(tmp, sizeof tmp, spec, (int)(v & 0xFF));
            break;
        }
        case 'p': {
            uint32_t v = *(uint32_t *)GPTR(argp); argp += 4;
            len = snprintf(tmp, sizeof tmp, "%08X", v);
            break;
        }
        case 'f': case 'F': case 'e': case 'E': case 'g': case 'G': case 'a': case 'A': {
            double d; memcpy(&d, GPTR(argp), 8); argp += 8;
            spec[sl++] = c; spec[sl] = 0;
            len = snprintf(tmp, sizeof tmp, spec, d);
            break;
        }
        case 's': case 'S': {
            uint32_t v = *(uint32_t *)GPTR(argp); argp += 4;
            if (c == 'S' || wide) {                       /* UTF-16 guest string: ASCII part */
                char a[512]; size_t k = 0;
                const uint16_t *w = GPTR(v);
                if (!v) { strcpy(a, "(null)"); k = 6; }
                else while (w[k] && k < sizeof a - 1) { a[k] = (char)(w[k] < 128 ? w[k] : '?'); k++; }
                a[k] = 0;
                spec[sl++] = 's'; spec[sl] = 0;
                len = snprintf(tmp, sizeof tmp, spec, a);
            } else {
                spec[sl++] = 's'; spec[sl] = 0;
                const char *s = v ? (const char *)GPTR(v) : "(null)";
                if (sl == 2) { EMIT(s, strlen(s)); continue; }   /* plain %s: no length limit */
                len = snprintf(tmp, sizeof tmp, spec, s);
            }
            break;
        }
        case 'n': argp += 4; continue;                       /* never write through %n */
        default: EMIT(start, (size_t)(p - start + 1)); continue;
        }
        if (len > 0) EMIT(tmp, (size_t)len < sizeof tmp ? (size_t)len : sizeof tmp - 1);
    }
    if (cap) out[n < cap ? n : cap - 1] = 0;
#undef EMIT
    return (int)n;
}
