/*
 * ff6_msvcr120.c - MSVCR120.dll (the VS2013 C runtime) for FF6.exe, on bionic.
 *
 * All of these are __cdecl (RET(x, 0): the caller pops) except the type_info methods
 * (__thiscall: this in ecx, the callee pops its arguments). Memory comes from the guest arena
 * (guest_malloc) so every pointer handed to lifted code is below 4 GB. A guest FILE* is a
 * 32-byte guest block mapped to a host FILE (the game never touches FILE fields directly: it
 * imports fgetc/fputc instead of using the getc/putc macros).
 *
 * First batch (M1): the CRT start-up path, memory, strings, formatting, files, sorting, threads.
 * Everything else FF6 imports from MSVCR120 still resolves to a self-naming stub.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "guest_alloc.h"
#include "ff6_hle.h"
#include "ff6_boot.h"

uint32_t ff6_thread_create(uint32_t start, uint32_t arg, uint32_t *tid);   /* ff6_kernel32.c */
void ff6_thread_exit(uint32_t code) __attribute__((noreturn));

/* ---- start-up and exit -------------------------------------------------------------------- */
static void c_nop(void)                  { RET(0, 0); }
static void c_configthreadlocale(void)   { RET(2, 0); }      /* _DISABLE_PER_THREAD_LOCALE */
static void c_crtGetShowWindowMode(void) { RET(1, 0); }      /* SW_SHOWNORMAL */
static void c_ismbblead(void)            { RET(0, 0); }      /* single-byte code page */
static void c_XcptFilter(void)           { RET(0, 0); }      /* EXCEPTION_CONTINUE_SEARCH */
static void c_controlfp_s(void) {                            /* (unsigned *cur, new, mask) */
    if (A32(0)) *(uint32_t *)GPTR(A32(0)) = 0x0009001Fu;     /* the default control word */
    RET(0, 0);
}
static void c_initterm(void) {                               /* (begin, end): void (*)(void) */
    for (uint32_t p = A32(0), e = A32(1); p < e; p += 4) {
        uint32_t f = *(uint32_t *)GPTR(p);
        if (f) hle_call_guest(f, 0, NULL);
    }
    RET(0, 0);
}
static void c_initterm_e(void) {                             /* (begin, end): int (*)(void) */
    for (uint32_t p = A32(0), e = A32(1); p < e; p += 4) {
        uint32_t f = *(uint32_t *)GPTR(p);
        if (f) { uint32_t r = hle_call_guest(f, 0, NULL); if (r) RET(r, 0); }
    }
    RET(0, 0);
}
static void c_getmainargs(void) {                            /* (int*, char***, char***, dowild, si) */
    static uint32_t argv, envp;
    if (!argv) {
        uint32_t *a = guest_calloc(2, 4), *e = guest_calloc(1, 4);
        char *s = guest_calloc(1, 16);
        strcpy(s, "FF6.exe");
        a[0] = GVA(s);
        argv = GVA(a); envp = GVA(e);
    }
    *(uint32_t *)GPTR(A32(0)) = 1;
    *(uint32_t *)GPTR(A32(1)) = argv;
    *(uint32_t *)GPTR(A32(2)) = envp;
    RET(0, 0);
}
static void c_onexit(void)    { RET(A32(0), 0); }            /* run at exit: not modelled (exit is immediate) */
static void c_dllonexit(void) { RET(A32(0), 0); }
static void c_exit(void)      { ff6_log("game called exit(%d)", (int)A32(0)); ff6_exit((int)A32(0)); }
static void c_amsg_exit(void) { ff6_log("STOP: C runtime fatal error _amsg_exit(%u)", A32(0)); ff6_exit(97); }
static void c_invoke_watson(void) { ff6_log("STOP: C runtime invalid parameter (_invoke_watson)"); ff6_exit(97); }
static void c_crtTerminateProcess(void) { ff6_log("game terminated the process (%u)", A32(0)); ff6_exit((int)A32(0)); }
static void c_crtUnhandledException(void) { ff6_log("STOP: unhandled exception reached the C runtime"); ff6_exit(97); }
static void c_purecall(void)  { ff6_log("STOP: pure virtual function call"); ff6_exit(97); }

/* ---- memory -------------------------------------------------------------------------------- */
static void c_malloc(void) {
    void *p = guest_malloc(A32(0) ? A32(0) : 1);
    if (!p) ff6_log("malloc(%u) failed: out of guest memory", A32(0));
    RETP(p, 0);
}
static void c_calloc(void)  { RETP(guest_calloc(A32(0), A32(1) ? A32(1) : 1), 0); }
static void c_realloc(void) { RETP(guest_realloc(GPTR(A32(0)), A32(1)), 0); }
static void c_free(void)    { if (A32(0)) guest_free(GPTR(A32(0))); RET(0, 0); }
static void c_memcpy(void)  { memcpy(GPTR(A32(0)), GPTR(A32(1)), A32(2)); RET(A32(0), 0); }
static void c_memmove(void) { memmove(GPTR(A32(0)), GPTR(A32(1)), A32(2)); RET(A32(0), 0); }
static void c_memset(void)  { memset(GPTR(A32(0)), (int)A32(1), A32(2)); RET(A32(0), 0); }
static void c_memchr(void)  { void *r = memchr(GPTR(A32(0)), (int)A32(1), A32(2)); RET(r ? GVA(r) : 0, 0); }
static void c_memcpy_s(void) {                               /* (dst, dstsz, src, count) */
    if (A32(3) > A32(1)) { memset(GPTR(A32(0)), 0, A32(1)); RET(34, 0); }
    memcpy(GPTR(A32(0)), GPTR(A32(2)), A32(3));
    RET(0, 0);
}

/* ---- strings ------------------------------------------------------------------------------- */
#define S(i) ((char *)GPTR(A32(i)))
static void c_strncpy(void) { strncpy(S(0), S(1), A32(2)); RET(A32(0), 0); }
static void c_strncat(void) { strncat(S(0), S(1), A32(2)); RET(A32(0), 0); }
static void c_strncmp(void) { RET((uint32_t)strncmp(S(0), S(1), A32(2)), 0); }
static void c_strchr(void)  { char *r = strchr(S(0), (int)A32(1)); RET(r ? GVA(r) : 0, 0); }
static void c_strstr(void)  { char *r = strstr(S(0), S(1)); RET(r ? GVA(r) : 0, 0); }
static void c_strnlen(void) { RET((uint32_t)strnlen(S(0), A32(1)), 0); }
static void c_atoi(void)    { RET((uint32_t)atoi(S(0)), 0); }
static void c_strtol(void) {
    char *end;
    long v = strtol(S(0), &end, (int)A32(2));
    if (A32(1)) *(uint32_t *)GPTR(A32(1)) = GVA(end);
    RET((uint32_t)(int32_t)v, 0);
}
static void c_strcpy_s(void) {                               /* (dst, size, src) */
    size_t n = strlen(S(2));
    if (n + 1 > A32(1)) { if (A32(1)) S(0)[0] = 0; RET(34, 0); }
    memcpy(S(0), S(2), n + 1);
    RET(0, 0);
}
static void c_strncpy_s(void) {                              /* (dst, dstsz, src, count|_TRUNCATE) */
    char *d = S(0); size_t cap = A32(1), cnt = A32(3);
    if (!cap) RET(22, 0);
    size_t n = strnlen(S(2), cnt == 0xFFFFFFFFu ? cap : cnt);
    int trunc = 0;
    if (n >= cap) { n = cap - 1; trunc = 1; }
    memmove(d, S(2), n);
    d[n] = 0;
    RET(trunc ? (cnt == 0xFFFFFFFFu ? 80u : 34u) : 0u, 0);
}
static void c_strtok(void) {
    static __thread char *save;
    char *r = strtok_r(A32(0) ? S(0) : NULL, S(1), &save);
    RET(r ? GVA(r) : 0, 0);
}

/* ---- formatting ---------------------------------------------------------------------------- */
static char g_fmt[1 << 16];
static void c_sprintf(void)    { RET((uint32_t)ff6_format(S(0), 1u << 30, S(1), FF6_VARARGS(2)), 0); }
static void c_sprintf_s(void)  { RET((uint32_t)ff6_format(S(0), A32(1), S(2), FF6_VARARGS(3)), 0); }
static void c_snprintf(void) {                               /* MSVC _snprintf: no NUL, -1 on overflow */
    size_t cnt = A32(1);
    int n = ff6_format(g_fmt, sizeof g_fmt, S(2), FF6_VARARGS(3));
    size_t k = (size_t)n < cnt ? (size_t)n : cnt;
    memcpy(S(0), g_fmt, k);
    if ((size_t)n < cnt) S(0)[n] = 0;
    RET((size_t)n <= cnt ? (uint32_t)n : 0xFFFFFFFFu, 0);
}
static void game_out(const char *s);
static int is_console(uint32_t va);
static FILE *host_file(uint32_t va);
static void game_out(const char *s) {
    size_t n = strlen(s);
    while (n && (s[n - 1] == '\n' || s[n - 1] == '\r')) n--;
    ff6_log("game: %.*s", (int)n, s);
}
static void c_printf(void) { int n = ff6_format(g_fmt, sizeof g_fmt, S(0), FF6_VARARGS(1)); game_out(g_fmt); RET((uint32_t)n, 0); }

/* ---- files --------------------------------------------------------------------------------- */
#define MAX_FILES 64
static uint32_t g_iob;                                       /* guest stdin/stdout/stderr blocks */
static struct { uint32_t va; FILE *fp; } g_files[MAX_FILES];

static void iob_init(void) { if (!g_iob) g_iob = GVA(guest_calloc(3, 32)); }
static int is_console(uint32_t va) { iob_init(); return va >= g_iob && va < g_iob + 96; }
static FILE *host_file(uint32_t va) {
    for (int i = 0; i < MAX_FILES; i++) if (g_files[i].va == va && va) return g_files[i].fp;
    return NULL;
}
static void c_iob_func(void) { iob_init(); RET(g_iob, 0); }

static void c_fopen(void) {                                  /* (path, mode) */
    char buf[1024], mode[8];
    size_t k = 0;
    for (const char *m = S(1); *m && k < sizeof mode - 1; m++)
        if (strchr("rwa+b", *m)) mode[k++] = *m;               /* drop t, c, n, S, R, T, D, ccs= */
    mode[k] = 0;
    const char *p = hle_host_path(S(0), buf, sizeof buf);
    FILE *fp = fopen(p ? p : buf, mode);
    if (!fp) { ff6_log("fopen(\"%s\", \"%s\") failed: %s", S(0), S(1), strerror(errno)); RET(0, 0); }
    for (int i = 0; i < MAX_FILES; i++)
        if (!g_files[i].va) {
            g_files[i].va = GVA(guest_calloc(1, 32));
            g_files[i].fp = fp;
            RET(g_files[i].va, 0);
        }
    fclose(fp);
    ff6_log("STOP: too many open files");
    ff6_exit(96);
}
/* Shared with ff6_msvcr120_ext.c: _fsopen/_wfsopen take fopen's first two arguments. */
void ff6_fopen_shim(void) { c_fopen(); }
void ff6_fputs_shim(void) {                                  /* fputs(str, FILE*) */
    if (is_console(A32(1))) { game_out(S(0)); RET(0, 0); }
    FILE *f = host_file(A32(1));
    RET(f ? (uint32_t)fputs(S(0), f) : 0xFFFFFFFFu, 0);
}

static void c_fclose(void) {
    for (int i = 0; i < MAX_FILES; i++)
        if (g_files[i].va == A32(0) && A32(0)) {
            int r = fclose(g_files[i].fp);
            guest_free(GPTR(g_files[i].va));
            g_files[i].va = 0; g_files[i].fp = NULL;
            RET((uint32_t)r, 0);
        }
    RET(0xFFFFFFFFu, 0);
}
static void c_fread(void)  { ff6_yield_machine(); FILE *f = host_file(A32(3)); RET(f ? (uint32_t)fread(GPTR(A32(0)), A32(1), A32(2), f) : 0, 0); }
static void c_fwrite(void) {
    if (is_console(A32(3))) {
        size_t n = (size_t)A32(1) * A32(2);
        char *b = malloc(n + 1); memcpy(b, GPTR(A32(0)), n); b[n] = 0; game_out(b); free(b);
        RET(A32(2), 0);
    }
    FILE *f = host_file(A32(3));
    RET(f ? (uint32_t)fwrite(GPTR(A32(0)), A32(1), A32(2), f) : 0, 0);
}
static void c_fprintf(void) {
    int n = ff6_format(g_fmt, sizeof g_fmt, S(1), FF6_VARARGS(2));
    if (is_console(A32(0))) game_out(g_fmt);
    else { FILE *f = host_file(A32(0)); if (f) fputs(g_fmt, f); }
    RET((uint32_t)n, 0);
}
static void c_fseek(void)    { FILE *f = host_file(A32(0)); RET(f ? (uint32_t)fseeko(f, (int32_t)A32(1), (int)A32(2)) : 0xFFFFFFFFu, 0); }
static void c_fseeki64(void) { FILE *f = host_file(A32(0)); RET(f ? (uint32_t)fseeko(f, (off_t)(int64_t)ff6_a64(1), (int)A32(3)) : 0xFFFFFFFFu, 0); }
static void c_ftell(void)    { FILE *f = host_file(A32(0)); RET(f ? (uint32_t)ftello(f) : 0xFFFFFFFFu, 0); }
static void c_feof(void)     { FILE *f = host_file(A32(0)); RET(f ? (uint32_t)feof(f) : 1, 0); }
static void c_fgetc(void)    { FILE *f = host_file(A32(0)); RET(f ? (uint32_t)fgetc(f) : 0xFFFFFFFFu, 0); }
static void c_fputc(void) {
    if (is_console(A32(1))) RET(A32(0), 0);
    FILE *f = host_file(A32(1)); RET(f ? (uint32_t)fputc((int)A32(0), f) : 0xFFFFFFFFu, 0);
}
static void c_ungetc(void)   { FILE *f = host_file(A32(1)); RET(f ? (uint32_t)ungetc((int)A32(0), f) : 0xFFFFFFFFu, 0); }
static void c_fflush(void)   { FILE *f = A32(0) ? host_file(A32(0)) : NULL; RET((uint32_t)(f ? fflush(f) : 0), 0); }
static void c_setvbuf(void)  { RET(0, 0); }
static void c_fgetpos(void) {
    FILE *f = host_file(A32(0));
    if (!f) RET(0xFFFFFFFFu, 0);
    int64_t pos = ftello(f);
    memcpy(GPTR(A32(1)), &pos, 8);
    RET(0, 0);
}
static void c_fsetpos(void) {
    FILE *f = host_file(A32(0));
    int64_t pos;
    memcpy(&pos, GPTR(A32(1)), 8);
    RET(f ? (uint32_t)fseeko(f, (off_t)pos, SEEK_SET) : 0xFFFFFFFFu, 0);
}

/* ---- misc ------------------------------------------------------------------------------------ */
static __thread uint32_t t_rand_seed = 1;
static void c_srand(void) { t_rand_seed = A32(0); RET(0, 0); }
static void c_rand(void) {                                   /* MSVC's LCG, so sequences match */
    t_rand_seed = t_rand_seed * 214013u + 2531011u;
    RET((t_rand_seed >> 16) & 0x7FFFu, 0);
}
static void c_time64(void) {
    int64_t t = (int64_t)time(NULL);
    if (A32(0)) memcpy(GPTR(A32(0)), &t, 8);
    g_edx = (uint32_t)((uint64_t)t >> 32);
    RET((uint32_t)t, 0);
}
static void c_errno(void) {
    static __thread uint32_t slot;
    if (!slot) slot = GVA(guest_calloc(1, 4));
    RET(slot, 0);
}
static void c_floor(void) { fp_push_impl(g_st, &g_fp_top, floor(ff6_adouble(0))); RET(0, 0); }
static void c_ceil(void)  { fp_push_impl(g_st, &g_fp_top, ceil(ff6_adouble(0))); RET(0, 0); }

/* qsort(base, n, size, cmp): a stable merge sort through guest memory, calling the game's
 * comparator (int __cdecl cmp(const void *, const void *)) for each comparison. */
static uint32_t g_qs_cmp, g_qs_size;
static int qs_less_eq(uint32_t a, uint32_t b) { uint32_t args[2] = {a, b}; return (int32_t)hle_call_guest(g_qs_cmp, 2, args) <= 0; }
static void qs_merge(uint32_t base, uint32_t tmp, uint32_t n) {
    if (n < 2) return;
    uint32_t h = n / 2, sz = g_qs_size;
    qs_merge(base, tmp, h);
    qs_merge(base + h * sz, tmp, n - h);
    uint32_t i = 0, j = h, k = 0;
    while (i < h && j < n) {
        uint32_t src = qs_less_eq(base + i * sz, base + j * sz) ? base + (i++) * sz : base + (j++) * sz;
        memcpy(GPTR(tmp + (k++) * sz), GPTR(src), sz);
    }
    while (i < h) memcpy(GPTR(tmp + (k++) * sz), GPTR(base + (i++) * sz), sz);
    while (j < n) memcpy(GPTR(tmp + (k++) * sz), GPTR(base + (j++) * sz), sz);
    memcpy(GPTR(base), GPTR(tmp), n * sz);
}
static void c_qsort(void) {
    uint32_t base = A32(0), n = A32(1), saved_cmp = g_qs_cmp, saved_size = g_qs_size;
    g_qs_size = A32(2); g_qs_cmp = A32(3);
    if (n > 1 && g_qs_size) {
        void *tmp = guest_malloc((size_t)n * g_qs_size);
        qs_merge(base, GVA(tmp), n);
        guest_free(tmp);
    }
    g_qs_cmp = saved_cmp; g_qs_size = saved_size;
    RET(0, 0);
}

/* ---- threads ------------------------------------------------------------------------------- */
static void c_beginthreadex(void) {                          /* (sec, stack, start, arg, flags, &tid) */
    uint32_t tid = 0;
    uint32_t h = ff6_thread_create(A32(2), A32(3), &tid);
    if (A32(5)) *(uint32_t *)GPTR(A32(5)) = tid;
    RET(h, 0);
}
static void c_endthreadex(void) { ff6_thread_exit(A32(0)); }

/* ---- operator new / delete ----------------------------------------------------------------- */
/* operator new throws std::bad_alloc when memory runs out; a null return would only fault later */
static void c_new(void) {
    void *p = guest_malloc(A32(0) ? A32(0) : 1);
    if (!p) {
        ff6_log("STOP: out of guest memory: operator new(%u) (std::bad_alloc)", A32(0));
        ff6_exit(96);
    }
    RETP(p, 0);
}
static void c_delete(void) { if (A32(0)) guest_free(GPTR(A32(0))); RET(0, 0); }

/* ---- type_info (__thiscall) ---------------------------------------------------------------- */
static void c_type_info_dtor(void) { RET(0, 0); }
static void c_type_info_eq(void) {                           /* this->name == other->name */
    const char *a = (const char *)GPTR(g_ecx + 8), *b = (const char *)GPTR(A32(0) + 8);
    RET(strcmp(a, b) == 0, 1);
}

const win32hle_shim ff6_msvcr120[] = {
    /* start-up / exit */
    { "__set_app_type", c_nop }, { "__crtSetUnhandledExceptionFilter", c_nop },
    { "__setusermatherr", c_nop }, { "_crt_debugger_hook", c_nop }, { "_cexit", c_nop },
    { "_lock", c_nop }, { "_unlock", c_nop }, { "_lock_file", c_nop }, { "_unlock_file", c_nop },
    { "_configthreadlocale", c_configthreadlocale }, { "__crtGetShowWindowMode", c_crtGetShowWindowMode },
    { "_ismbblead", c_ismbblead }, { "_XcptFilter", c_XcptFilter }, { "_controlfp_s", c_controlfp_s },
    { "_initterm", c_initterm }, { "_initterm_e", c_initterm_e }, { "__getmainargs", c_getmainargs },
    { "_onexit", c_onexit }, { "__dllonexit", c_dllonexit },
    { "exit", c_exit }, { "_exit", c_exit }, { "_amsg_exit", c_amsg_exit },
    { "_invoke_watson", c_invoke_watson }, { "__crtTerminateProcess", c_crtTerminateProcess },
    { "__crtUnhandledException", c_crtUnhandledException }, { "_purecall", c_purecall },
    /* memory */
    { "malloc", c_malloc }, { "calloc", c_calloc }, { "realloc", c_realloc }, { "free", c_free },
    { "_calloc_crt", c_calloc }, { "memcpy", c_memcpy }, { "memmove", c_memmove }, { "memset", c_memset },
    { "memchr", c_memchr }, { "memcpy_s", c_memcpy_s },
    { "??2@YAPAXI@Z", c_new }, { "??3@YAXPAX@Z", c_delete }, { "??_V@YAXPAX@Z", c_delete },
    /* strings */
    { "strncpy", c_strncpy }, { "strncat", c_strncat }, { "strncmp", c_strncmp }, { "strchr", c_strchr },
    { "strstr", c_strstr }, { "strnlen", c_strnlen }, { "atoi", c_atoi }, { "strtol", c_strtol },
    { "strcpy_s", c_strcpy_s }, { "strncpy_s", c_strncpy_s }, { "strtok", c_strtok },
    /* formatting */
    { "sprintf", c_sprintf }, { "sprintf_s", c_sprintf_s }, { "_snprintf", c_snprintf },
    { "printf", c_printf }, { "fprintf", c_fprintf },
    /* files */
    { "__iob_func", c_iob_func }, { "fopen", c_fopen }, { "fclose", c_fclose }, { "fread", c_fread },
    { "fwrite", c_fwrite }, { "fseek", c_fseek }, { "_fseeki64", c_fseeki64 }, { "ftell", c_ftell },
    { "feof", c_feof }, { "fgetc", c_fgetc }, { "fputc", c_fputc }, { "ungetc", c_ungetc },
    { "fflush", c_fflush }, { "setvbuf", c_setvbuf }, { "fgetpos", c_fgetpos }, { "fsetpos", c_fsetpos },
    /* misc */
    { "srand", c_srand }, { "rand", c_rand }, { "_time64", c_time64 }, { "_errno", c_errno },
    { "floor", c_floor }, { "ceil", c_ceil }, { "qsort", c_qsort },
    { "_beginthreadex", c_beginthreadex }, { "_endthreadex", c_endthreadex },
    { "??1type_info@@UAE@XZ", c_type_info_dtor }, { "??8type_info@@QBE_NABV0@@Z", c_type_info_eq },
    { 0, 0 }
};
