/*
 * ff6_msvcp120.c - MSVCP120.dll (the VS2013 C++ library), first part: its C-style thread
 * primitives (_Mtx_*, _Cnd_*), the library lock (_Lockit) and the throw helpers.
 *
 * The iostream/locale classes FF6 also imports (basic_streambuf, basic_istream/ostream,
 * codecvt, locale, _Fiopen) are not reimplemented here: the plan is to lift msvcp120.dll from
 * the game folder as a second module when the game first reaches them (docs/ROADMAP.md, M1).
 *
 * _Mtx_t / _Cnd_t are opaque handles the library allocates; here they are indexes into host
 * tables (recursive mutexes: VS2013's _Mtx is built on critical sections). A blocking lock or
 * wait releases the machine lock (pcrecomp patch 0022) so the owning guest thread can run.
 * Calling conventions: the _Mtx/_Cnd functions are __cdecl; _Lockit's members are __thiscall.
 */
#define _GNU_SOURCE
#include <pthread.h>
#include <string.h>
#include "guest_alloc.h"
#include "ff6_hle.h"
#include "ff6_boot.h"

#define MAX_SYNC 512
#define H_MTX 0x6D000000u
#define H_CND 0x6C000000u
static pthread_mutex_t g_mtx[MAX_SYNC];
static pthread_cond_t g_cnd[MAX_SYNC];
static int g_mtx_used[MAX_SYNC], g_cnd_used[MAX_SYNC];
static pthread_mutex_t g_sync_mu = PTHREAD_MUTEX_INITIALIZER;

static uint32_t mtx_new(void) {
    pthread_mutex_lock(&g_sync_mu);
    for (uint32_t i = 1; i < MAX_SYNC; i++)
        if (!g_mtx_used[i]) {
            pthread_mutexattr_t a;
            pthread_mutexattr_init(&a);
            pthread_mutexattr_settype(&a, PTHREAD_MUTEX_RECURSIVE);
            pthread_mutex_init(&g_mtx[i], &a);
            pthread_mutexattr_destroy(&a);
            g_mtx_used[i] = 1;
            pthread_mutex_unlock(&g_sync_mu);
            return H_MTX | i;
        }
    pthread_mutex_unlock(&g_sync_mu);
    ff6_log("STOP: out of std::mutex slots");
    ff6_exit(96);
}
static pthread_mutex_t *mtx_of(uint32_t h) {
    uint32_t i = h & 0xFFFFu;
    if ((h & 0xFF000000u) != H_MTX || i >= MAX_SYNC || !g_mtx_used[i]) {
        ff6_log("STOP: bad std::mutex handle 0x%08X", h);
        ff6_exit(96);
    }
    return &g_mtx[i];
}
static void lock_released(pthread_mutex_t *m) {
    if (pthread_mutex_trylock(m) != 0) {
        int d = mach_release_all();
        pthread_mutex_lock(m);
        mach_reacquire(d);
    }
}

/* int _Mtx_init(_Mtx_t *mtx, int type) */
static void p_Mtx_init(void)    { *(uint32_t *)GPTR(A32(0)) = mtx_new(); RET(0, 0); }
static void p_Mtx_destroy(void) {
    uint32_t h = A32(0), i = h & 0xFFFFu;
    if ((h & 0xFF000000u) == H_MTX && i < MAX_SYNC && g_mtx_used[i]) {
        pthread_mutex_destroy(&g_mtx[i]);
        g_mtx_used[i] = 0;
    }
    RET(0, 0);
}
static void p_Mtx_lock(void)    { lock_released(mtx_of(A32(0))); RET(0, 0); }
static void p_Mtx_unlock(void)  { pthread_mutex_unlock(mtx_of(A32(0))); RET(0, 0); }

/* int _Cnd_init(_Cnd_t *cnd) */
static void p_Cnd_init(void) {
    pthread_mutex_lock(&g_sync_mu);
    for (uint32_t i = 1; i < MAX_SYNC; i++)
        if (!g_cnd_used[i]) {
            pthread_cond_init(&g_cnd[i], NULL);
            g_cnd_used[i] = 1;
            pthread_mutex_unlock(&g_sync_mu);
            *(uint32_t *)GPTR(A32(0)) = H_CND | i;
            RET(0, 0);
        }
    pthread_mutex_unlock(&g_sync_mu);
    ff6_log("STOP: out of std::condition_variable slots");
    ff6_exit(96);
}
static pthread_cond_t *cnd_of(uint32_t h) {
    uint32_t i = h & 0xFFFFu;
    if ((h & 0xFF000000u) != H_CND || i >= MAX_SYNC || !g_cnd_used[i]) {
        ff6_log("STOP: bad std::condition_variable handle 0x%08X", h);
        ff6_exit(96);
    }
    return &g_cnd[i];
}
static void p_Cnd_destroy(void) {
    uint32_t h = A32(0), i = h & 0xFFFFu;
    if ((h & 0xFF000000u) == H_CND && i < MAX_SYNC && g_cnd_used[i]) {
        pthread_cond_destroy(&g_cnd[i]);
        g_cnd_used[i] = 0;
    }
    RET(0, 0);
}
/* int _Cnd_wait(_Cnd_t cnd, _Mtx_t mtx): the guest holds mtx (once: std::unique_lock). */
static void p_Cnd_wait(void) {
    pthread_cond_t *c = cnd_of(A32(0));
    pthread_mutex_t *m = mtx_of(A32(1));
    int d = mach_release_all();
    pthread_cond_wait(c, m);
    mach_reacquire(d);
    RET(0, 0);
}
static void p_Cnd_signal(void) { pthread_cond_signal(cnd_of(A32(0))); RET(0, 0); }

/* std::_Lockit(int kind) / ~_Lockit(): the library's global locks, one per kind. */
static pthread_mutex_t g_lockit[8];
static pthread_once_t g_lockit_once = PTHREAD_ONCE_INIT;
static void lockit_init(void) {
    pthread_mutexattr_t a;
    pthread_mutexattr_init(&a);
    pthread_mutexattr_settype(&a, PTHREAD_MUTEX_RECURSIVE);
    for (int i = 0; i < 8; i++) pthread_mutex_init(&g_lockit[i], &a);
    pthread_mutexattr_destroy(&a);
}
__attribute__((unused)) static void p_Lockit_ctor(void) {   /* __thiscall(int kind) */
    pthread_once(&g_lockit_once, lockit_init);
    uint32_t kind = A32(0) & 7u;
    *(uint32_t *)GPTR(g_ecx) = kind;                      /* _Lockit { int _Locktype; } */
    lock_released(&g_lockit[kind]);
    RET(g_ecx, 1);
}
__attribute__((unused)) static void p_Lockit_dtor(void) {   /* __thiscall() */
    pthread_once(&g_lockit_once, lockit_init);
    pthread_mutex_unlock(&g_lockit[*(uint32_t *)GPTR(g_ecx) & 7u]);
    RET(0, 0);
}

/* The library's throw helpers: C++ exceptions are only raised on errors in FF6.exe (47 catch(...)
 * blocks, 42 of 49 throws are rethrows; docs/NOTES.md), so reaching one is a stop with the reason. */
static void p_Xout_of_range(void) { ff6_log("STOP: std::out_of_range: %s", A32(0) ? (char *)GPTR(A32(0)) : ""); ff6_exit(97); }
static void p_Xlength_error(void) { ff6_log("STOP: std::length_error: %s", A32(0) ? (char *)GPTR(A32(0)) : ""); ff6_exit(97); }
static void p_Xbad_alloc(void)    { ff6_log("STOP: std::bad_alloc"); ff6_exit(97); }
static void p_Throw_C_error(void) { ff6_log("STOP: std::system_error from the C thread library (code %d)", (int)A32(0)); ff6_exit(97); }
static void p_error_map(void) {
    static uint32_t msg;
    if (!msg) { char *s = guest_calloc(1, 16); strcpy(s, "unknown error"); msg = GVA(s); }
    RET(msg, 0);
}

const win32hle_shim ff6_msvcp120[] = {
    { "_Mtx_init", p_Mtx_init }, { "_Mtx_destroy", p_Mtx_destroy },
    { "_Mtx_lock", p_Mtx_lock }, { "_Mtx_unlock", p_Mtx_unlock },
    { "_Cnd_init", p_Cnd_init }, { "_Cnd_destroy", p_Cnd_destroy },
    { "_Cnd_wait", p_Cnd_wait }, { "_Cnd_signal", p_Cnd_signal },
    /* _Lockit: the lifted msvcp120.dll's own (its internal callers and FF6.exe must share one
     * lock); p_Lockit_ctor/dtor stay for a build without the second module. */
    { "?_Xout_of_range@std@@YAXPBD@Z", p_Xout_of_range }, { "?_Xlength_error@std@@YAXPBD@Z", p_Xlength_error },
    { "?_Xbad_alloc@std@@YAXXZ", p_Xbad_alloc }, { "?_Throw_C_error@std@@YAXH@Z", p_Throw_C_error },
    { "?_Winerror_map@std@@YAPBDH@Z", p_error_map }, { "?_Syserror_map@std@@YAPBDH@Z", p_error_map },
    { 0, 0 }
};
