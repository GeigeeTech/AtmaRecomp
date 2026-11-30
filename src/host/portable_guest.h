/*
 * portable_guest.h - force-included (-include) into the generated C on non-x86 hosts.
 *
 * Adapted from FF7Recomp src/host/portable_guest.h (bhuiyah/ff7-recomp-android, GPL-3.0),
 * itself adapted from codepdbh/nfsu2-recompiled arm64_guest.h (MIT).
 *
 * The lift emits x86-only intrinsics for two instructions; this supplies portable versions
 * so the same generated C builds for arm64 (Android) and x86-64 hosts.
 *   rdtsc -> a stable virtual 1 GHz counter (CLOCK_MONOTONIC in ns).
 *   cpuid -> a fixed "GenuineIntel" answer advertising x87, TSC, CX8, CMOV, MMX, SSE, SSE2.
 *            FF6.exe (VS2013) is built for SSE2 and checks for it through the CRT.
 *
 * It also turns every lifted function entry and direct call site into a one-bit test,
 * so native replacements (mods, fixes, the HLE of patched code) are switched on at run
 * time without re-lifting. FF6.exe's .text: VA 0x00401000 .. 0x00B43890.
 */
#ifndef FF6_PORTABLE_GUEST_H
#define FF6_PORTABLE_GUEST_H
#if !defined(_MSC_VER)
#include <time.h>
#define RECOMP_GENERATED_CODE
#include "recomp_types.h"

static inline uint64_t ff6_guest_rdtsc(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t)t.tv_sec * 1000000000ull + (uint64_t)t.tv_nsec;
}
#define __rdtsc() ff6_guest_rdtsc()

static inline void ff6_guest_cpuid(uint32_t leaf) {
    g_eax = g_ebx = g_ecx = g_edx = 0;
    if (leaf == 0) {
        g_eax = 1; g_ebx = 0x756e6547u; g_edx = 0x49656e69u; g_ecx = 0x6c65746eu;   /* "GenuineIntel" */
    } else if (leaf == 1) {
        g_eax = 0x00000663u;
        g_edx = ((1u << 0) | (1u << 4) | (1u << 8) | (1u << 15) | (1u << 23) | (1u << 25) | (1u << 26)) & g_cpuid_edx1;
    } else if (leaf == 0x80000000u) {
        g_eax = 0x80000001u;
    }
}
#undef CPUID
#define CPUID(a, b, c, d) do { RECOMP_REGS_OUT(); ff6_guest_cpuid((a)); RECOMP_REGS_IN(); } while (0)
#endif

/* ---- entry overrides (src/host/ff6_overrides.c) ----------------------------------------
 * Every lifted function entry -- reached by a direct call or through the dispatch table --
 * tests one bit for its VA; if set, the native replacement runs on the current guest state
 * ([esp] = return address, arguments above it) and the lifted body is skipped. */
extern uint32_t ff6_override_bits[];
void ff6_run_override(uint32_t va);
#define FF6_TEXT_LO 0x00401000u
#define FF6_TEXT_HI 0x00B44000u
#define FF6_OVERRIDDEN(va) \
    ((uint32_t)((va) - FF6_TEXT_LO) < (FF6_TEXT_HI - FF6_TEXT_LO) && \
     (ff6_override_bits[((va) - FF6_TEXT_LO) >> 5] >> (((va) - FF6_TEXT_LO) & 31u) & 1u))

#undef RECOMP_ENTER
#ifdef RECOMP_TRACE
#define FF6_ENTER_TRACE(va) recomp_trace_enter(va)
#else
#define FF6_ENTER_TRACE(va) ((void)0)
#endif
#define RECOMP_ENTER(va) do { \
    g_cur_func = (va); RECOMP_FLAGS_IN(); FF6_ENTER_TRACE(va); \
    if (__builtin_expect(FF6_OVERRIDDEN(va), 0)) { \
        RECOMP_REGS_OUT(); ff6_run_override(va); RECOMP_REGS_IN(); RECOMP_RETURN(); \
    } \
} while (0)

/* ---- call-site hooks and patched-code variants (src/host/ff6_overrides.c) ---------------
 * Every direct call is RECOMP_CALL_AT(site, f) / RECOMP_ICALL_AT(site, va): one bit test.
 * RECOMP_CODE_MATCH selects a lifted variant of patched code (Atma Weapon's .dif/.ips
 * patches to ff6.exe) by comparing the bytes currently in guest memory. */
extern uint32_t ff6_callsite_bits[];
extern uint32_t ff6_callsite_cur;
void ff6_run_callsite(void);
int ff6_code_match(uint32_t va, const char *bytes, const char *mask, uint32_t n);
#define FF6_CALLSITE_HOOKED(site) \
    ((uint32_t)((site) - FF6_TEXT_LO) < (FF6_TEXT_HI - FF6_TEXT_LO) && \
     (ff6_callsite_bits[((site) - FF6_TEXT_LO) >> 5] >> (((site) - FF6_TEXT_LO) & 31u) & 1u))
#undef RECOMP_CALL_AT
#define RECOMP_CALL_AT(site, func) do { \
    if (__builtin_expect(FF6_CALLSITE_HOOKED(site), 0)) { ff6_callsite_cur = (site); RECOMP_CALL(ff6_run_callsite); } \
    else { RECOMP_CALL(func); } \
} while (0)
#undef RECOMP_ICALL_AT
#define RECOMP_ICALL_AT(site, target_va) do { \
    if (__builtin_expect(FF6_CALLSITE_HOOKED(site), 0)) { ff6_callsite_cur = (site); RECOMP_CALL(ff6_run_callsite); } \
    else { RECOMP_ICALL(target_va); } \
} while (0)
#undef RECOMP_CODE_MATCH
#define RECOMP_CODE_MATCH(va, bytes, mask, n) ff6_code_match((va), (bytes), (mask), (n))
#endif
