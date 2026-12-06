/*
 * ff6_msvcr120_ext.c - the MSVCR120 functions msvcp120.dll (FF6.exe's lifted C++ library) needs
 * beyond FF6.exe's own: its DLL start-up, the "C" locale it builds its facets from, strings,
 * character classes, file opening, std::exception objects, a few math functions.
 *
 * All __cdecl (RET(x, 0)) except the std::exception / bad_cast / type_info members, which are
 * __thiscall (this = ecx; the callee pops its arguments). The ConcRT exports msvcp120 imports
 * (Concurrency::critical_section, event, scheduler) back std::thread/async, which FF6 does not
 * use through it; they stay self-naming stubs.
 */
#define _GNU_SOURCE
#include <ctype.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/stat.h>
#include "guest_alloc.h"
#include "ff6_hle.h"
#include "ff6_boot.h"

void ff6_cs_init(uint32_t va);                    /* ff6_kernel32.c */

static uint32_t gstr(const char *s) {             /* a permanent guest copy of a string */
    char *g = guest_malloc(strlen(s) + 1);
    strcpy(g, s);
    return GVA(g);
}
static uint32_t gwstr(const char *s) {            /* ... as UTF-16 (ASCII input) */
    size_t n = strlen(s);
    uint16_t *w = guest_malloc((n + 1) * 2);
    for (size_t i = 0; i <= n; i++) w[i] = (uint16_t)(unsigned char)s[i];
    return GVA(w);
}
#define S(i) ((char *)GPTR(A32(i)))

/* ---- DLL start-up: CRT heap, fiber-local storage, critical sections ------------------------ */
static void x_malloc_crt(void)  { RETP(guest_malloc(A32(0) ? A32(0) : 1), 0); }
static void x_realloc_crt(void) { RETP(guest_realloc(GPTR(A32(0)), A32(1)), 0); }
static void x_conc_alloc(void)  { RETP(guest_malloc(A32(0) ? A32(0) : 1), 0); }
static void x_conc_free(void)   { if (A32(0)) guest_free(GPTR(A32(0))); RET(0, 0); }

#define FLS_SLOTS 64
static __thread uint32_t t_fls[FLS_SLOTS];
static uint32_t g_fls_next = 1;
static void x_FlsAlloc(void)    { RET(g_fls_next < FLS_SLOTS ? g_fls_next++ : 0xFFFFFFFFu, 0); }
static void x_FlsFree(void)     { RET(1, 0); }
static void x_FlsGetValue(void) { uint32_t i = A32(0); RET(i < FLS_SLOTS ? t_fls[i] : 0, 0); }
static void x_FlsSetValue(void) { uint32_t i = A32(0); if (i < FLS_SLOTS) t_fls[i] = A32(1); RET(i < FLS_SLOTS, 0); }
static void x_InitCSEx(void)    { ff6_cs_init(A32(0)); RET(1, 0); }       /* (cs, spin, flags) */
static void x_crtSleep(void) {
    uint32_t ms = A32(0);
    int d = mach_release_all();
    usleep(ms * 1000u);
    mach_reacquire(d);
    RET(0, 0);
}
static void x_zero(void) { RET(0, 0); }

/* ---- the "C" locale ------------------------------------------------------------------------- */
static void x_setlocale(void) {                                  /* (category, locale) */
    static uint32_t c;
    if (!c) c = gstr("C");
    if (A32(1) && strcmp(S(1), "C") && strcmp(S(1), "") ) ff6_log("note: setlocale(%u, \"%s\") answered \"C\"", A32(0), S(1));
    RET(c, 0);
}
static void x_mb_cur_max(void) { RET(1, 0); }
static void x_lc_locale_name(void) {                             /* wchar_t *[6]: all NULL = "C" */
    static uint32_t a;
    if (!a) a = GVA(guest_calloc(6, 4));
    RET(a, 0);
}

static void x_GetLocaleInfoEx(void) {                            /* (locale, type, dst, count) */
    /* _Getdateorder asks for LOCALE_ILDATE. Match the time table's month-first long date. */
    if (A32(1) != 0x22) RET(0, 0);
    int count = (int32_t)A32(3);
    if (!count) RET(2, 0);                                      /* includes the UTF-16 terminator */
    if (!A32(2) || count < 2) RET(0, 0);
    uint16_t *dst = GPTR(A32(2));
    dst[0] = '0';
    dst[1] = 0;
    RET(2, 0);
}

/* _pctype: MSVC character classes for the "C" locale, indexable from -1 (EOF). */
static void x_pctype(void) {
    static uint32_t t;
    if (!t) {
        uint16_t *tab = guest_calloc(257, 2);
        for (int c = 0; c < 128; c++) {
            uint16_t f = 0;
            if (isupper(c)) f |= 0x1 | 0x100;
            if (islower(c)) f |= 0x2 | 0x100;
            if (isdigit(c)) f |= 0x4;
            if (isspace(c)) f |= 0x8;
            if (ispunct(c)) f |= 0x10;
            if (iscntrl(c)) f |= 0x20;
            if (c == ' ') f |= 0x40;
            if (isxdigit(c)) f |= 0x80;
            tab[c + 1] = f;
        }
        t = GVA(tab + 1);
    }
    RET(t, 0);
}
static void x_localeconv(void) {                                  /* MSVC struct lconv */
    static uint32_t lc;
    if (!lc) {
        uint32_t *l = guest_calloc(32, 4);
        uint32_t empty = gstr(""), wempty = gwstr("");
        l[0] = gstr(".");                                          /* decimal_point */
        for (int i = 1; i < 10; i++) l[i] = empty;                 /* thousands_sep .. negative_sign */
        memset((uint8_t *)&l[10], 127, 8);                         /* the CHAR_MAX fields */
        l[12] = gwstr(".");                                        /* _W_decimal_point */
        for (int i = 13; i < 22; i++) l[i] = wempty;
        lc = GVA(l);
    }
    RET(lc, 0);
}
static const char *k_days[] = {"Sun","Sunday","Mon","Monday","Tue","Tuesday","Wed","Wednesday",
                               "Thu","Thursday","Fri","Friday","Sat","Saturday"};
static const char *k_months[] = {"Jan","January","Feb","February","Mar","March","Apr","April",
                                 "May","May","Jun","June","Jul","July","Aug","August","Sep","September",
                                 "Oct","October","Nov","November","Dec","December"};
static uint32_t colon_list(const char **v, int n, int wide) {    /* ":Sun:Sunday:Mon:..." */
    char buf[512] = "";
    for (int i = 0; i < n; i++) { strcat(buf, ":"); strcat(buf, v[i]); }
    return wide ? gwstr(buf) : gstr(buf);
}
static void x_Getdays(void)    { RET(colon_list(k_days, 14, 0), 0); }
static void x_Getmonths(void)  { RET(colon_list(k_months, 24, 0), 0); }
static void x_W_Getdays(void)  { RET(colon_list(k_days, 14, 1), 0); }
static void x_W_Getmonths(void){ RET(colon_list(k_months, 24, 1), 0); }
/* The 32-bit MSVCR120 date/time table stores guest pointers. _Timevec frees the
 * result as one allocation, so the narrow and wide strings belong to that block. */
static void x_Gettnames(void) {
    enum { TIME_NAME_COUNT = 43 };
    struct lc_time_data {
        uint32_t narrow[TIME_NAME_COUNT];
        int32_t calendar_type, refcount;
        uint32_t wide[TIME_NAME_COUNT], locale_name;
    };
    static const uint16_t locale_name[] = {'e', 'n', '-', 'U', 'S', 0};
    const char *names[TIME_NAME_COUNT];
    int k = 0;
    for (int i = 0; i < 14; i += 2) names[k++] = k_days[i];
    for (int i = 1; i < 14; i += 2) names[k++] = k_days[i];
    for (int i = 0; i < 24; i += 2) names[k++] = k_months[i];
    for (int i = 1; i < 24; i += 2) names[k++] = k_months[i];
    names[k++] = "AM";
    names[k++] = "PM";
    names[k++] = "MM/dd/yy";
    names[k++] = "dddd, MMMM dd, yyyy";
    names[k++] = "HH:mm:ss";

    size_t lengths[TIME_NAME_COUNT], narrow_bytes = 0;
    for (int i = 0; i < TIME_NAME_COUNT; i++) {
        lengths[i] = strlen(names[i]) + 1;
        narrow_bytes += lengths[i];
    }
    size_t padded_bytes = (narrow_bytes + 1) & ~(size_t)1;
    struct lc_time_data *data = guest_malloc(sizeof *data + padded_bytes
                                            + narrow_bytes * sizeof(uint16_t) + sizeof locale_name);
    if (!data) RET(0, 0);
    data->calendar_type = 1;                                     /* Gregorian */
    data->refcount = 0;
    char *narrow = (char *)(data + 1);
    uint16_t *wide = (uint16_t *)(narrow + padded_bytes);
    for (int i = 0; i < TIME_NAME_COUNT; i++) {
        data->narrow[i] = GVA(narrow);
        data->wide[i] = GVA(wide);
        memcpy(narrow, names[i], lengths[i]);
        for (size_t j = 0; j < lengths[i]; j++) wide[j] = (unsigned char)names[i][j];
        narrow += lengths[i];
        wide += lengths[i];
    }
    data->locale_name = GVA(wide);
    memcpy(wide, locale_name, sizeof locale_name);
    RETP(data, 0);
}
static void x_Strftime(void) {                                    /* (buf, max, fmt, tm, lc_time) */
    struct tm tm;
    const int32_t *g = GPTR(A32(3));
    memset(&tm, 0, sizeof tm);
    tm.tm_sec = g[0]; tm.tm_min = g[1]; tm.tm_hour = g[2]; tm.tm_mday = g[3]; tm.tm_mon = g[4];
    tm.tm_year = g[5]; tm.tm_wday = g[6]; tm.tm_yday = g[7]; tm.tm_isdst = g[8];
    RET((uint32_t)strftime(S(0), A32(1), S(2), &tm), 0);
}
/* CompareString/LCMapString wrappers (collate and ctype facets, "C" locale). */
static void x_CompareStringA(void) {                              /* (locale, flags, s1, n1, s2, n2, cp) */
    int n1 = (int)A32(3), n2 = (int)A32(5);
    const char *a = S(2), *b = S(4);
    if (n1 < 0) n1 = (int)strlen(a);
    if (n2 < 0) n2 = (int)strlen(b);
    int c = memcmp(a, b, (size_t)(n1 < n2 ? n1 : n2));
    if (!c) c = n1 - n2;
    RET(c < 0 ? 1u : c > 0 ? 3u : 2u, 0);
}
static void x_LCMapStringA(void) {                                /* (locale, flags, src, n, dst, dn, cp, err) */
    int n = (int)A32(3), dn = (int)A32(5);
    if (n < 0) n = (int)strlen(S(2)) + 1;
    if (!dn) RET((uint32_t)n, 0);
    int k = n < dn ? n : dn;
    uint32_t fl = A32(1);
    for (int i = 0; i < k; i++) {
        unsigned char ch = (unsigned char)S(2)[i];
        S(4)[i] = (char)((fl & 0x100) ? tolower(ch) : (fl & 0x200) ? toupper(ch) : ch);
    }
    RET((uint32_t)k, 0);
}

/* ---- strings and character classes --------------------------------------------------------- */
static void x_strlen(void)  { RET((uint32_t)strlen(S(0)), 0); }
static void x_strcmp(void)  { RET((uint32_t)strcmp(S(0), S(1)), 0); }
static void x_memcmp(void)  { RET((uint32_t)memcmp(GPTR(A32(0)), GPTR(A32(1)), A32(2)), 0); }
static void x_strcspn(void) { RET((uint32_t)strcspn(S(0), S(1)), 0); }
static void x_wcslen(void)  { const uint16_t *w = GPTR(A32(0)); uint32_t n = 0; while (w[n]) n++; RET(n, 0); }
static void x_wcsdup(void) {
    const uint16_t *w = GPTR(A32(0)); uint32_t n = 0; while (w[n]) n++;
    uint16_t *d = guest_malloc((n + 1) * 2); memcpy(d, w, (n + 1) * 2); RETP(d, 0);
}
static void x_wcscpy_s(void) {                                     /* (dst, n, src) */
    const uint16_t *s = GPTR(A32(2)); uint16_t *d = GPTR(A32(0)); uint32_t n = 0;
    while (s[n]) n++;
    if (n + 1 > A32(1)) { if (A32(1)) d[0] = 0; RET(34, 0); }
    memcpy(d, s, (n + 1) * 2); RET(0, 0);
}
#define CTYPE(fn, f) static void fn(void) { RET((uint32_t)(f((int)(A32(0) & 0xFF)) != 0), 0); }
CTYPE(x_isupper, isupper) CTYPE(x_islower, islower) CTYPE(x_isspace, isspace) CTYPE(x_isdigit, isdigit)
CTYPE(x_isxdigit, isxdigit) CTYPE(x_isalnum, isalnum)
static void x_tolower(void) { RET((uint32_t)tolower((int)(A32(0) & 0xFF)), 0); }

/* ---- files and directories ------------------------------------------------------------------ */
void ff6_fopen_shim(void);                                        /* ff6_msvcr120.c: fopen(path, mode) */
static void x_fsopen(void) { ff6_fopen_shim(); }                  /* (path, mode, shflag): same layout */
static void x_wfsopen(void) {                                      /* (wpath, wmode, shflag) */
    static char path[1024], mode[16];
    const uint16_t *w = GPTR(A32(0)), *m = GPTR(A32(1));
    size_t k;
    for (k = 0; w[k] && k < sizeof path - 1; k++) path[k] = (char)w[k];
    path[k] = 0;
    for (k = 0; m[k] && k < sizeof mode - 1; k++) mode[k] = (char)m[k];
    mode[k] = 0;
    /* rewrite the two arguments in place as guest narrow strings and reuse fopen */
    uint32_t gp = gstr(path), gm = gstr(mode);
    *(uint32_t *)GPTR(g_esp + 4) = gp;
    *(uint32_t *)GPTR(g_esp + 8) = gm;
    ff6_fopen_shim();
}
static void x_getcwd(void) {                                       /* (buf, n) */
    if (!A32(0)) { char t[1024]; RET(getcwd(t, sizeof t) ? gstr(t) : 0, 0); }
    RET(getcwd(S(0), A32(1)) ? A32(0) : 0, 0);
}
static void x_mkdir(void) { char b[1024]; const char *p = hle_host_path(S(0), b, sizeof b); RET((uint32_t)mkdir(p, 0755), 0); }

/* ---- std::exception / bad_cast (__thiscall); exception = { vfptr, _Mywhat, _Mydofree } ------- */
static uint32_t exc_vtable(void) {
    static uint32_t vt;
    if (!vt) {
        uint32_t *v = guest_calloc(4, 4);
        v[0] = hle_resolve_or_stub("MSVCR120.dll!std::exception vtable[0] (scalar deleting dtor)");
        v[1] = hle_resolve("?what@exception@std@@UBEPBDXZ");
        vt = GVA(v);
    }
    return vt;
}
static void set_exc(uint32_t self, uint32_t what, int dofree) {
    uint32_t *o = GPTR(self);
    o[0] = exc_vtable(); o[1] = what; o[2] = (uint32_t)dofree;
}
static void e_ctor(void)        { set_exc(g_ecx, 0, 0); RET(g_ecx, 0); }
static void e_ctor_str(void)    { const char *s = GPTR(*(uint32_t *)GPTR(A32(0))); set_exc(g_ecx, gstr(s ? s : ""), 1); RET(g_ecx, 1); }
static void e_ctor_str_nf(void) { set_exc(g_ecx, *(uint32_t *)GPTR(A32(0)), 0); RET(g_ecx, 2); }
static void e_copy(void) {
    const uint32_t *src = GPTR(A32(0));
    if (src[2] && src[1]) set_exc(g_ecx, gstr((const char *)GPTR(src[1])), 1);
    else set_exc(g_ecx, src[1], 0);
    *(uint32_t *)GPTR(g_ecx) = src[0];                              /* keep the derived vtable */
    RET(g_ecx, 1);
}
static void e_dtor(void) {
    uint32_t *o = GPTR(g_ecx);
    if (o[2] && o[1]) guest_free(GPTR(o[1]));
    o[1] = 0; o[2] = 0;
    RET(0, 0);
}
static void e_what(void) {
    static uint32_t unk;
    if (!unk) unk = gstr("Unknown exception");
    uint32_t w = ((uint32_t *)GPTR(g_ecx))[1];
    RET(w ? w : unk, 0);
}
static void bc_ctor_str(void) { set_exc(g_ecx, A32(0), 0); RET(g_ecx, 1); }   /* bad_cast(const char *) */

/* _CxxThrowException(object, ThrowInfo*): exceptions only happen on errors in FF6 (docs/NOTES.md);
 * name the thrown type and stop. ThrowInfo -> CatchableTypeArray -> [0] -> TypeDescriptor name. */
static void x_CxxThrowException(void) {
    const char *type = "(rethrow)";
    uint32_t ti = A32(1);
    if (ti) {
        uint32_t cta = ((uint32_t *)GPTR(ti))[3];
        uint32_t ct0 = ((uint32_t *)GPTR(cta))[1];
        uint32_t td = ((uint32_t *)GPTR(ct0))[1];
        type = (const char *)GPTR(td + 8);
    }
    const char *what = "";
    if (A32(0) && ti) {
        uint32_t w = ((uint32_t *)GPTR(A32(0)))[1];
        if (w && w < 0x80000000u) what = (const char *)GPTR(w);
    }
    ff6_log("STOP: C++ exception thrown: %s %s", type, what);
    ff6_exit(97);
}
static void x_terminate(void) { ff6_log("STOP: std::terminate()"); ff6_exit(97); }
static void x_abort(void)     { ff6_log("STOP: abort()"); ff6_exit(97); }

/* ---- math (results on the x87 stack) and the rest ------------------------------------------ */
static void x_ldexp(void) { fp_push_impl(g_st, &g_fp_top, ldexp(ff6_adouble(0), (int)A32(2))); RET(0, 0); }
static void x_sqrt(void)  { fp_push_impl(g_st, &g_fp_top, sqrt(ff6_adouble(0))); RET(0, 0); }
static void x_log(void)   { fp_push_impl(g_st, &g_fp_top, log(ff6_adouble(0))); RET(0, 0); }
static void x_rand_s(void) { *(uint32_t *)GPTR(A32(0)) = arc4random(); RET(0, 0); }

/* ---- for ftgl.dll (FTGL + FreeType, VS2013) -------------------------------------------------- */
/* _CIatan2: x87 register convention, y in ST(1), x in ST(0); both popped, the result pushed. */
static void x_CIatan2(void) {
    double x = fp_pop_impl(g_st, &g_fp_top), y = fp_pop_impl(g_st, &g_fp_top);
    fp_push_impl(g_st, &g_fp_top, atan2(y, x));
    RET(0, 0);
}
/* _libm_sse2_sqrt_precise: the argument and the result in xmm0's low double. */
static void x_sse2_sqrt(void) { g_xmm[0].f64[0] = sqrt(g_xmm[0].f64[0]); RET(0, 0); }
/* The rest of the family FF6.exe imports (pow: x in xmm0, y in xmm1). */
static void x_sse2_sin(void)  { g_xmm[0].f64[0] = sin(g_xmm[0].f64[0]); RET(0, 0); }
static void x_sse2_cos(void)  { g_xmm[0].f64[0] = cos(g_xmm[0].f64[0]); RET(0, 0); }
static void x_sse2_tan(void)  { g_xmm[0].f64[0] = tan(g_xmm[0].f64[0]); RET(0, 0); }
static void x_sse2_acos(void) { g_xmm[0].f64[0] = acos(g_xmm[0].f64[0]); RET(0, 0); }
static void x_sse2_pow(void)  { g_xmm[0].f64[0] = pow(g_xmm[0].f64[0], g_xmm[1].f64[0]); RET(0, 0); }
/* _setjmp3(jmp_buf, count, ...): FreeType arms a setjmp around every TrueType cmap validation
 * (ft_validator); a longjmp happens only on a corrupt font. The buffer keeps MSVC's layout
 * (ebp, ebx, edi, esi, esp, return address) for the log; longjmp itself stops. */
static void x_setjmp3(void) {
    uint32_t *jb = GPTR(A32(0));
    jb[0] = g_ebp; jb[1] = g_ebx; jb[2] = g_edi; jb[3] = g_esi; jb[4] = g_esp + 4; jb[5] = MEM32(g_esp);
    RET(0, 0);
}
static void x_longjmp(void) {
    ff6_log("STOP: longjmp(%08X, %d) (a FreeType error on a damaged font?) is not implemented",
            A32(0), (int)A32(1));
    ff6_exit(97);
}
static void x_new_arr(void) {
    void *p = guest_malloc(A32(0) ? A32(0) : 1);
    if (!p) {
        ff6_log("STOP: out of guest memory: operator new[](%u) (std::bad_alloc)", A32(0));
        ff6_exit(96);
    }
    RETP(p, 0);
}
static void x_strdup(void) {
    const char *s = GPTR(A32(0));
    if (!A32(0)) { RET(0, 0); return; }
    size_t n = strlen(s) + 1;
    char *d = guest_malloc(n);
    memcpy(d, s, n);
    RETP(d, 0);
}
static void x_atol(void)     { RET((uint32_t)(int32_t)atol((const char *)GPTR(A32(0))), 0); }
/* div(num, den) returns an 8-byte div_t in edx:eax (MSVC: small structs come back in registers) */
static void x_div(void) {
    int32_t n = (int32_t)A32(0), d = (int32_t)A32(1);
    g_edx = (uint32_t)(n % d);
    RET((uint32_t)(n / d), 0);
}
static void x_iswspace(void) { uint32_t c = A32(0) & 0xFFFF; RET(c == ' ' || (c >= 9 && c <= 13) || c == 0x3000 || c == 0xA0, 0); }
static void x_strrchr(void)  { char *r = strrchr((char *)GPTR(A32(0)), (int)(A32(1) & 0xFF)); RET(r ? GVA(r) : 0, 0); }
static void x_wcsncmp(void) {                                 /* Windows wchar_t: 16-bit */
    const uint16_t *a = GPTR(A32(0)), *b = GPTR(A32(1));
    for (uint32_t i = 0, n = A32(2); i < n; i++) {
        if (a[i] != b[i]) { RET(a[i] < b[i] ? (uint32_t)-1 : 1u, 0); return; }
        if (!a[i]) break;
    }
    RET(0, 0);
}
static void x_fputs(void);
void ff6_fputs_shim(void);
static void x_fputs(void) { ff6_fputs_shim(); }

/* ---- RTTI: typeid and dynamic_cast on MSVC's 32-bit RTTI records -------------------------------
 * An object's vftable[-1] is its RTTICompleteObjectLocator {signature, offset, cdOffset,
 * TypeDescriptor*, ClassHierarchyDescriptor*}; the hierarchy {signature, attributes,
 * numBaseClasses, BaseClassDescriptor**} lists every base with its TypeDescriptor and its place
 * in the complete object, PMD {mdisp, pdisp, vdisp}. A TypeDescriptor (a type_info) is
 * {vftable, spare, decorated name}; two are the same type when the pointers or the names match. */
static int rtti_same(uint32_t a, uint32_t b) {
    return a == b || (a && b && !strcmp((const char *)GPTR(a + 8), (const char *)GPTR(b + 8)));
}
static uint32_t rtti_complete_object(uint32_t obj, uint32_t col) {
    uint32_t p = obj - MEM32(col + 4);
    if (MEM32(col + 8)) p -= MEM32(obj - MEM32(col + 8));
    return p;
}
static uint32_t rtti_pmd(uint32_t complete, uint32_t bcd) {
    int32_t off = (int32_t)MEM32(bcd + 8), pdisp = (int32_t)MEM32(bcd + 12), vdisp = (int32_t)MEM32(bcd + 16);
    if (pdisp >= 0) off += pdisp + (int32_t)MEM32(MEM32(complete + pdisp) + vdisp);
    return complete + (uint32_t)off;
}
static void rtti_stop(const char *what, uint32_t ty) {
    ff6_log("STOP: C++ exception thrown: %s (%s)", what, ty ? (const char *)GPTR(ty + 8) : "?");
    ff6_exit(97);
}
/* __RTtypeid(object): the type_info of its dynamic type. */
static void x_RTtypeid(void) {
    uint32_t obj = A32(0);
    if (!obj) rtti_stop("std::bad_typeid (typeid of a null pointer)", 0);
    uint32_t col = MEM32(MEM32(obj) - 4);
    RET(MEM32(col + 12), 0);
}
/* __RTDynamicCast(inptr, VfDelta, SrcType, TargetType, isReference): the TargetType sub-object of
 * inptr's complete object, or 0 (a reference cast throws std::bad_cast). The first visible,
 * unambiguous base of the target type is taken: exact for single and non-virtual multiple
 * inheritance without repeated bases, which is what FF6 and FTGL use. */
static void x_RTDynamicCast(void) {
    uint32_t in = A32(0), target = A32(3), is_ref = A32(4);
    if (!in) { RET(0, 0); return; }
    uint32_t col = MEM32(MEM32(in) - 4);
    uint32_t complete = rtti_complete_object(in, col);
    uint32_t chd = MEM32(col + 16), n = MEM32(chd + 8), arr = MEM32(chd + 12);
    for (uint32_t i = 0; i < n; i++) {
        uint32_t bcd = MEM32(arr + 4 * i);
        if (!rtti_same(MEM32(bcd), target) || (MEM32(bcd + 20) & 3u)) continue;  /* NOTVISIBLE|AMBIGUOUS */
        RET(rtti_pmd(complete, bcd), 0);
        return;
    }
    if (is_ref) rtti_stop("std::bad_cast (dynamic_cast to a reference)", target);
    RET(0, 0);
}

const win32hle_shim ff6_msvcr120_ext[] = {
    { "__RTtypeid", x_RTtypeid }, { "__RTDynamicCast", x_RTDynamicCast },
    { "_malloc_crt", x_malloc_crt }, { "_realloc_crt", x_realloc_crt },
    { "?Alloc@Concurrency@@YAPAXI@Z", x_conc_alloc }, { "?Free@Concurrency@@YAXPAX@Z", x_conc_free },
    { "__crtFlsAlloc", x_FlsAlloc }, { "__crtFlsFree", x_FlsFree },
    { "__crtFlsGetValue", x_FlsGetValue }, { "__crtFlsSetValue", x_FlsSetValue },
    { "__crtInitializeCriticalSectionEx", x_InitCSEx }, { "__crtSleep", x_crtSleep },
    { "__crtIsPackagedApp", x_zero }, { "__CppXcptFilter", x_zero }, { "__uncaught_exception", x_zero },
    { "__clean_type_info_names_internal", x_zero }, { "?_set_new_handler@@YAP6AHI@ZP6AHI@Z@Z", x_zero },
    { "setlocale", x_setlocale }, { "___lc_codepage_func", x_zero }, { "___lc_collate_cp_func", x_zero },
    { "___lc_locale_name_func", x_lc_locale_name }, { "___mb_cur_max_func", x_mb_cur_max },
    { "__pctype_func", x_pctype }, { "localeconv", x_localeconv },
    { "_Getdays", x_Getdays }, { "_Getmonths", x_Getmonths }, { "_Gettnames", x_Gettnames },
    { "_W_Getdays", x_W_Getdays }, { "_W_Getmonths", x_W_Getmonths }, { "_W_Gettnames", x_Gettnames },
    { "_Strftime", x_Strftime },
    { "__crtCompareStringA", x_CompareStringA }, { "__crtLCMapStringA", x_LCMapStringA },
    { "__crtGetLocaleInfoEx", x_GetLocaleInfoEx },
    { "strlen", x_strlen }, { "strcmp", x_strcmp }, { "memcmp", x_memcmp }, { "strcspn", x_strcspn },
    { "wcslen", x_wcslen }, { "_wcsdup", x_wcsdup }, { "wcscpy_s", x_wcscpy_s },
    { "isupper", x_isupper }, { "islower", x_islower }, { "isspace", x_isspace }, { "isdigit", x_isdigit },
    { "isxdigit", x_isxdigit }, { "isalnum", x_isalnum }, { "tolower", x_tolower },
    { "_fsopen", x_fsopen }, { "_wfsopen", x_wfsopen }, { "_getcwd", x_getcwd }, { "_mkdir", x_mkdir },
    { "fputs", x_fputs },
    { "??0exception@std@@QAE@XZ", e_ctor }, { "??0exception@std@@QAE@ABQBD@Z", e_ctor_str },
    { "??0exception@std@@QAE@ABQBDH@Z", e_ctor_str_nf }, { "??0exception@std@@QAE@ABV01@@Z", e_copy },
    { "??1exception@std@@UAE@XZ", e_dtor }, { "?what@exception@std@@UBEPBDXZ", e_what },
    { "??0bad_cast@std@@QAE@PBD@Z", bc_ctor_str }, { "??0bad_cast@std@@QAE@ABV01@@Z", e_copy },
    { "??1bad_cast@std@@UAE@XZ", e_dtor },
    { "_CxxThrowException", x_CxxThrowException }, { "?terminate@@YAXXZ", x_terminate }, { "abort", x_abort },
    { "ldexp", x_ldexp }, { "sqrt", x_sqrt }, { "log", x_log }, { "rand_s", x_rand_s },
    { "_CIatan2", x_CIatan2 }, { "_libm_sse2_sqrt_precise", x_sse2_sqrt },
    { "_libm_sse2_sin_precise", x_sse2_sin }, { "_libm_sse2_cos_precise", x_sse2_cos },
    { "_libm_sse2_tan_precise", x_sse2_tan }, { "_libm_sse2_acos_precise", x_sse2_acos },
    { "_libm_sse2_pow_precise", x_sse2_pow },
    { "_setjmp3", x_setjmp3 }, { "longjmp", x_longjmp }, { "??_U@YAPAXI@Z", x_new_arr },
    { "_strdup", x_strdup }, { "atol", x_atol }, { "div", x_div }, { "iswspace", x_iswspace },
    { "strrchr", x_strrchr }, { "wcsncmp", x_wcsncmp },
    { 0, 0 }
};
