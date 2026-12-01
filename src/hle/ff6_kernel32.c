/*
 * ff6_kernel32.c - the KERNEL32 imports of FF6.exe that pcrecomp's win32hle lacks (22 of 29),
 * plus Sleep (win32hle's holds the machine lock while sleeping), and the thread/event/critical-
 * section objects behind them and behind MSVCR120's _beginthreadex.
 *
 * Every wait releases the machine lock (mach_release_all, pcrecomp patch 0022) so the guest
 * thread it waits for can run lifted code.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/stat.h>
#include "guest_alloc.h"
#include "ff6_hle.h"
#include "ff6_boot.h"

#define ERROR_ALREADY_EXISTS 183u
#define WAIT_OBJECT_0        0u
#define WAIT_TIMEOUT         0x102u
#define WAIT_FAILED          0xFFFFFFFFu
#define INFINITE             0xFFFFFFFFu

/* ---- time --------------------------------------------------------------------------------- */
static uint64_t filetime_now(void) {
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    return ((uint64_t)ts.tv_sec + 11644473600ull) * 10000000ull + (uint64_t)ts.tv_nsec / 100u;
}
static void put64(uint32_t va, uint64_t v) { memcpy(GPTR(va), &v, 8); }

static void k_GetSystemTimeAsFileTime(void) { put64(A32(0), filetime_now()); RETV(1); }
static void k_GetSystemTime(void) {                       /* (SYSTEMTIME*) */
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    struct tm tm;
    gmtime_r(&ts.tv_sec, &tm);
    uint16_t *st = GPTR(A32(0));
    st[0] = (uint16_t)(tm.tm_year + 1900); st[1] = (uint16_t)(tm.tm_mon + 1); st[2] = (uint16_t)tm.tm_wday;
    st[3] = (uint16_t)tm.tm_mday; st[4] = (uint16_t)tm.tm_hour; st[5] = (uint16_t)tm.tm_min;
    st[6] = (uint16_t)tm.tm_sec; st[7] = (uint16_t)(ts.tv_nsec / 1000000);
    RETV(1);
}
static void k_SystemTimeToFileTime(void) {                /* (const SYSTEMTIME*, FILETIME*) */
    const uint16_t *st = GPTR(A32(0));
    struct tm tm = {0};
    tm.tm_year = st[0] - 1900; tm.tm_mon = st[1] - 1; tm.tm_mday = st[3];
    tm.tm_hour = st[4]; tm.tm_min = st[5]; tm.tm_sec = st[6];
    time_t t = timegm(&tm);
    put64(A32(1), ((uint64_t)t + 11644473600ull) * 10000000ull + (uint64_t)st[7] * 10000u);
    RET(1, 2);
}
static void k_QueryPerformanceCounter(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    put64(A32(0), (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec);
    RET(1, 1);
}
static void k_QueryPerformanceFrequency(void) { put64(A32(0), 1000000000ull); RET(1, 1); }

static void k_Sleep(void) {
    uint32_t ms = A32(0);
    int d = mach_release_all();
    if (ms == 0) sched_yield(); else usleep(ms * 1000u);
    mach_reacquire(d);
    RETV(1);
}

/* ---- process, CPU, debugger, pointers ------------------------------------------------------ */
static void k_GetCurrentProcessId(void) { RET((uint32_t)getpid(), 0); }
static void k_IsDebuggerPresent(void)   { RET(0, 0); }
/* PF_MMX (3), PF_XMMI (6, SSE), PF_XMMI64 (10, SSE2): the lift executes these. Not SSE3+ and
 * not PF_FASTFAIL (23): __fastfail is `int 0x29`, which the lift cannot express. */
static void k_IsProcessorFeaturePresent(void) {
    uint32_t f = A32(0);
    RET(f == 3 || f == 6 || f == 10, 1);
}
static void k_EncodePointer(void) { RET(A32(0), 1); }
static void k_DecodePointer(void) { RET(A32(0), 1); }

static void k_GetCommandLineW(void) {
    static uint32_t cmd;
    if (!cmd) {
        static const char s[] = "FF6.exe";
        uint16_t *w = guest_calloc(sizeof s, 2);
        for (size_t i = 0; i < sizeof s; i++) w[i] = (uint16_t)s[i];
        cmd = GVA(w);
    }
    RET(cmd, 0);
}

/* ---- files ---------------------------------------------------------------------------------- */
static int stat_guest(uint32_t path_va, struct stat *st) {
    char buf[1024];
    const char *p = hle_host_path((const char *)GPTR(path_va), buf, sizeof buf);
    return stat(p ? p : buf, st);
}
static uint64_t ft_from(time_t t) { return ((uint64_t)t + 11644473600ull) * 10000000ull; }

static void k_GetFileAttributesA(void) {
    struct stat st;
    if (stat_guest(A32(0), &st) != 0) { hle_set_last_error(2u); RET(0xFFFFFFFFu, 1); }
    RET(S_ISDIR(st.st_mode) ? 0x10u : 0x80u, 1);
}
static void k_GetFileAttributesExA(void) {                /* (path, level, WIN32_FILE_ATTRIBUTE_DATA*) */
    struct stat st;
    if (stat_guest(A32(0), &st) != 0) { hle_set_last_error(2u); RET(0, 3); }
    uint32_t *d = GPTR(A32(2));
    d[0] = S_ISDIR(st.st_mode) ? 0x10u : 0x80u;
    uint64_t c = ft_from(st.st_ctime), a = ft_from(st.st_atime), w = ft_from(st.st_mtime);
    memcpy(&d[1], &c, 8); memcpy(&d[3], &a, 8); memcpy(&d[5], &w, 8);
    d[7] = (uint32_t)((uint64_t)st.st_size >> 32); d[8] = (uint32_t)st.st_size;
    RET(1, 3);
}
/* GetFileTime(h, create, access, write): save and settings checks use the open file. */
static void k_GetFileTime(void) {
    const char *setting = getenv("FF6_FILE_TIMESTAMPS");
    if (setting && !strcmp(setting, "0")) {
        uint64_t now = filetime_now();
        for (int i = 1; i <= 3; i++) if (A32(i)) put64(A32(i), now);
        RET(1, 4);
    }
    struct stat st;
    if (!hle_file_stat(A32(0), &st)) {
        hle_set_last_error(6u);  /* ERROR_INVALID_HANDLE */
        RET(0, 4);
    }
    if (A32(1)) put64(A32(1), ft_from(st.st_ctime) + (uint64_t)st.st_ctim.tv_nsec / 100u);
    if (A32(2)) put64(A32(2), ft_from(st.st_atime) + (uint64_t)st.st_atim.tv_nsec / 100u);
    if (A32(3)) put64(A32(3), ft_from(st.st_mtime) + (uint64_t)st.st_mtim.tv_nsec / 100u);
    RET(1, 4);
}

/* ---- kernel objects: events and threads ---------------------------------------------------- */
#define MAX_OBJ 256
#define OBJ_BASE 0x7E000000u
typedef struct {
    int used, kind;                     /* 1 = event, 2 = thread */
    int manual, signaled;               /* event */
    char name[128];
    pthread_t thread;                   /* thread */
    uint32_t start, arg, exit_code, done;
} kobj;
static kobj g_obj[MAX_OBJ];
static pthread_mutex_t g_obj_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_obj_cv = PTHREAD_COND_INITIALIZER;

static kobj *obj_of(uint32_t h) {
    if ((h & 0xFF000000u) != OBJ_BASE) return NULL;
    uint32_t i = (h - OBJ_BASE) / 4u;
    return i < MAX_OBJ && g_obj[i].used ? &g_obj[i] : NULL;
}
static uint32_t obj_new(int kind) {
    for (uint32_t i = 1; i < MAX_OBJ; i++)
        if (!g_obj[i].used) { memset(&g_obj[i], 0, sizeof g_obj[i]); g_obj[i].used = 1; g_obj[i].kind = kind; return OBJ_BASE + 4u * i; }
    ff6_log("STOP: out of kernel object slots");
    ff6_exit(96);
}

static void k_CreateEventW(void) {                        /* (sa, manualReset, initialState, name) */
    char name[128] = "";
    const uint16_t *w = GPTR(A32(3));
    if (A32(3)) { size_t k = 0; while (w[k] && k < sizeof name - 1) { name[k] = (char)w[k]; k++; } name[k] = 0; }
    pthread_mutex_lock(&g_obj_mu);
    if (name[0])
        for (int i = 1; i < MAX_OBJ; i++)
            if (g_obj[i].used && g_obj[i].kind == 1 && !strcmp(g_obj[i].name, name)) {
                pthread_mutex_unlock(&g_obj_mu);
                hle_set_last_error(ERROR_ALREADY_EXISTS);
                RET(OBJ_BASE + 4u * (uint32_t)i, 4);
            }
    uint32_t h = obj_new(1);
    kobj *o = obj_of(h);
    o->manual = A32(1) != 0; o->signaled = A32(2) != 0;
    snprintf(o->name, sizeof o->name, "%s", name);
    pthread_mutex_unlock(&g_obj_mu);
    hle_set_last_error(0);
    RET(h, 4);
}
static void k_SetEvent(void) {
    pthread_mutex_lock(&g_obj_mu);
    kobj *o = obj_of(A32(0));
    if (o && o->kind == 1) { o->signaled = 1; pthread_cond_broadcast(&g_obj_cv); }
    pthread_mutex_unlock(&g_obj_mu);
    RET(o != NULL, 1);
}
static void k_ResetEvent(void) {
    pthread_mutex_lock(&g_obj_mu);
    kobj *o = obj_of(A32(0));
    if (o && o->kind == 1) o->signaled = 0;
    pthread_mutex_unlock(&g_obj_mu);
    RET(o != NULL, 1);
}

/* Wait for an event or a thread, the machine released meanwhile. */
/* A wait that lasts is logged once (FF6_WAIT_LOG=0 turns it off): a game that stops with every
 * thread asleep names what it waits for, and from where. */
#define LONG_WAIT_S 5
static void long_wait_note(uint32_t h, uint32_t from) {
    static int off = -1, notes;
    if (off < 0) { const char *e = getenv("FF6_WAIT_LOG"); off = e && !strcmp(e, "0"); }
    if (off || ++notes > 16) return;                       /* idle workers wait like this too */
    kobj *o = obj_of(h);
    if (o && o->kind == 1)
        ff6_log("wait: a guest thread has waited %d s for event 0x%08X \"%s\" (%s, %s), in lifted func 0x%08X",
                LONG_WAIT_S, h, o->name, o->manual ? "manual" : "auto", o->signaled ? "set" : "not set", from);
    else if (o && o->kind == 2)
        ff6_log("wait: a guest thread has waited %d s for thread 0x%08X (start 0x%08X) to end, in lifted func 0x%08X",
                LONG_WAIT_S, h, o->start, from);
    else
        ff6_log("wait: a guest thread has waited %d s for handle 0x%08X, in lifted func 0x%08X", LONG_WAIT_S, h, from);
}

uint32_t ff6_wait(uint32_t h, uint32_t ms) {
    struct timespec dl, note;
    clock_gettime(CLOCK_REALTIME, &dl);
    note = dl;
    note.tv_sec += LONG_WAIT_S;
    int noted = 0;
    uint32_t from = g_cur_func;                            /* the lifted function that called */
    if (ms != INFINITE) {
        dl.tv_sec += ms / 1000u;
        dl.tv_nsec += (long)(ms % 1000u) * 1000000L;
        if (dl.tv_nsec >= 1000000000L) { dl.tv_sec++; dl.tv_nsec -= 1000000000L; }
    }
    int d = mach_release_all();
    uint32_t rc = WAIT_FAILED;
    pthread_mutex_lock(&g_obj_mu);
    for (;;) {
        kobj *o = obj_of(h);
        if (!o) break;
        int ready = o->kind == 1 ? o->signaled : (int)o->done;
        if (ready) {
            if (o->kind == 1 && !o->manual) o->signaled = 0;
            rc = WAIT_OBJECT_0;
            break;
        }
        if (ms == 0) { rc = WAIT_TIMEOUT; break; }
        int long_wait = !noted && (ms == INFINITE || ms > LONG_WAIT_S * 1000u);
        int e = long_wait ? pthread_cond_timedwait(&g_obj_cv, &g_obj_mu, &note)
              : ms == INFINITE ? pthread_cond_wait(&g_obj_cv, &g_obj_mu)
              : pthread_cond_timedwait(&g_obj_cv, &g_obj_mu, &dl);
        if (e == ETIMEDOUT && long_wait) { noted = 1; long_wait_note(h, from); continue; }
        if (e == ETIMEDOUT) { rc = WAIT_TIMEOUT; break; }
    }
    pthread_mutex_unlock(&g_obj_mu);
    mach_reacquire(d);
    return rc;
}
static void k_WaitForSingleObject(void) {
    uint32_t h = A32(0), ms = A32(1);
    uint32_t rc = ff6_wait(h, ms);
    if (rc == WAIT_FAILED) ff6_log("note: WaitForSingleObject on unknown handle 0x%08X", h);
    RET(rc, 2);
}

/* Threads (MSVCR120 _beginthreadex): a host thread with its own guest stack and TIB (host_lite
 * makes them on first mach_enter), running the guest start routine through hle_call_guest. */
static void *thread_main(void *p) {
    kobj *o = p;
    uint32_t arg = o->arg;
    uint32_t rc = hle_call_guest(o->start, 1, &arg);
    pthread_mutex_lock(&g_obj_mu);
    o->exit_code = rc; o->done = 1;
    pthread_cond_broadcast(&g_obj_cv);
    pthread_mutex_unlock(&g_obj_mu);
    return NULL;
}
uint32_t ff6_thread_create(uint32_t start, uint32_t arg, uint32_t *tid) {
    pthread_mutex_lock(&g_obj_mu);
    uint32_t h = obj_new(2);
    kobj *o = obj_of(h);
    o->start = start; o->arg = arg;
    pthread_mutex_unlock(&g_obj_mu);
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 64u << 20);
    int e = pthread_create(&o->thread, &attr, thread_main, o);
    pthread_attr_destroy(&attr);
    if (e) { ff6_log("STOP: could not create a game thread (%d)", e); ff6_exit(96); }
    pthread_detach(o->thread);
    if (tid) *tid = (uint32_t)(h & 0xFFFFu);
    ff6_log("guest thread started: start 0x%08X arg 0x%08X handle 0x%08X", start, arg, h);
    return h;
}
/* _endthreadex from inside the thread's lifted code: finish it here. */
void ff6_thread_exit(uint32_t code) {
    pthread_mutex_lock(&g_obj_mu);
    for (int i = 1; i < MAX_OBJ; i++)
        if (g_obj[i].used && g_obj[i].kind == 2 && pthread_equal(g_obj[i].thread, pthread_self())) {
            g_obj[i].exit_code = code; g_obj[i].done = 1;
        }
    pthread_cond_broadcast(&g_obj_cv);
    pthread_mutex_unlock(&g_obj_mu);
    mach_release_all();
    pthread_exit(NULL);
}

/* ---- critical sections: a recursive host mutex per guest CRITICAL_SECTION address ---------- */
#define MAX_CS 1024
static struct { uint32_t va; pthread_mutex_t mu; } g_cs[MAX_CS];
static pthread_mutex_t g_cs_mu = PTHREAD_MUTEX_INITIALIZER;

static pthread_mutex_t *cs_of(uint32_t va, int create) {
    pthread_mutex_lock(&g_cs_mu);
    int free_i = -1;
    for (int i = 0; i < MAX_CS; i++) {
        if (g_cs[i].va == va) { pthread_mutex_unlock(&g_cs_mu); return &g_cs[i].mu; }
        if (!g_cs[i].va && free_i < 0) free_i = i;
    }
    if (!create || free_i < 0) {
        pthread_mutex_unlock(&g_cs_mu);
        if (create) { ff6_log("STOP: out of critical-section slots"); ff6_exit(96); }
        return NULL;
    }
    pthread_mutexattr_t a;
    pthread_mutexattr_init(&a);
    pthread_mutexattr_settype(&a, PTHREAD_MUTEX_RECURSIVE);
    pthread_mutex_init(&g_cs[free_i].mu, &a);
    pthread_mutexattr_destroy(&a);
    g_cs[free_i].va = va;
    pthread_mutex_unlock(&g_cs_mu);
    return &g_cs[free_i].mu;
}
static void k_InitializeCriticalSection(void) { cs_of(A32(0), 1); RETV(1); }
void ff6_cs_init(uint32_t va) { cs_of(va, 1); }      /* MSVCR120 __crtInitializeCriticalSectionEx */
static void k_EnterCriticalSection(void) {
    pthread_mutex_t *m = cs_of(A32(0), 1);
    if (pthread_mutex_trylock(m) != 0) {           /* held by another guest thread: let it run */
        int d = mach_release_all();
        pthread_mutex_lock(m);
        mach_reacquire(d);
    }
    RETV(1);
}
static void k_LeaveCriticalSection(void) {
    pthread_mutex_t *m = cs_of(A32(0), 0);
    if (m) pthread_mutex_unlock(m);
    RETV(1);
}
static void k_DeleteCriticalSection(void) {
    uint32_t va = A32(0);
    pthread_mutex_lock(&g_cs_mu);
    for (int i = 0; i < MAX_CS; i++)
        if (g_cs[i].va == va) { pthread_mutex_destroy(&g_cs[i].mu); g_cs[i].va = 0; }
    pthread_mutex_unlock(&g_cs_mu);
    RETV(1);
}

/* ---- for msvcp120.dll ------------------------------------------------------------------------ */
static void k_GetCurrentThread(void)          { RET(0xFFFFFFFEu, 0); }   /* pseudo-handle */
static void k_AreFileApisANSI(void)           { RET(1, 0); }
static void k_DisableThreadLibraryCalls(void) { RET(1, 1); }
static void k_GetExitCodeThread(void) {                                 /* (h, LPDWORD) */
    pthread_mutex_lock(&g_obj_mu);
    kobj *o = obj_of(A32(0));
    uint32_t code = o && o->kind == 2 ? (o->done ? o->exit_code : 259u /* STILL_ACTIVE */) : 0;
    pthread_mutex_unlock(&g_obj_mu);
    if (A32(1)) *(uint32_t *)GPTR(A32(1)) = code;
    RET(o != NULL, 2);
}

const win32hle_shim ff6_kernel32[] = {
    { "GetCurrentThread",           k_GetCurrentThread },
    { "AreFileApisANSI",            k_AreFileApisANSI },
    { "DisableThreadLibraryCalls",  k_DisableThreadLibraryCalls },
    { "GetExitCodeThread",          k_GetExitCodeThread },
    { "GetSystemTimeAsFileTime",    k_GetSystemTimeAsFileTime },
    { "GetSystemTime",              k_GetSystemTime },
    { "SystemTimeToFileTime",       k_SystemTimeToFileTime },
    { "QueryPerformanceCounter",    k_QueryPerformanceCounter },
    { "QueryPerformanceFrequency",  k_QueryPerformanceFrequency },
    { "Sleep",                      k_Sleep },
    { "GetCurrentProcessId",        k_GetCurrentProcessId },
    { "IsDebuggerPresent",          k_IsDebuggerPresent },
    { "IsProcessorFeaturePresent",  k_IsProcessorFeaturePresent },
    { "EncodePointer",              k_EncodePointer },
    { "DecodePointer",              k_DecodePointer },
    { "GetCommandLineW",            k_GetCommandLineW },
    { "GetFileAttributesA",         k_GetFileAttributesA },
    { "GetFileAttributesExA",       k_GetFileAttributesExA },
    { "GetFileTime",                k_GetFileTime },
    { "CreateEventW",               k_CreateEventW },
    { "SetEvent",                   k_SetEvent },
    { "ResetEvent",                 k_ResetEvent },
    { "WaitForSingleObject",        k_WaitForSingleObject },
    { "InitializeCriticalSection",  k_InitializeCriticalSection },
    { "EnterCriticalSection",       k_EnterCriticalSection },
    { "LeaveCriticalSection",       k_LeaveCriticalSection },
    { "DeleteCriticalSection",      k_DeleteCriticalSection },
    { 0, 0 }
};
