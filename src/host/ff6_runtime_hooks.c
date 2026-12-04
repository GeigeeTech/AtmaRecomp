/*
 * ff6_runtime_hooks.c - the host side of recomp_types.h's contract for FF6.
 * Adapted from FF7Recomp src/host/ff7_runtime_hooks.c (bhuiyah/ff7-recomp-android, GPL-3.0).
 *
 * Every way the lifted code can leave the lifted model unexpectedly stops the run and says
 * where: an indirect call/jump to an address nothing lifted (RECOMP_STRICT_ICALL), an
 * instruction the lifter could not express (or an excluded case-label entry), or a hook site
 * with no handler. No silent fallbacks. A stop ends the game process (it runs in its own
 * process on Android, so the launcher stays up and shows the log).
 */
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include "recomp_types.h"
#include "win32hle.h"
#include "ff6_boot.h"

extern const char *g_cur_import;   /* host_lite.c: the shim being run, for diagnostics */

static void dump_regs(void) {
    fprintf(stderr,
            "  eax=%08X ebx=%08X ecx=%08X edx=%08X\n"
            "  esi=%08X edi=%08X ebp=%08X esp=%08X  fs=%08X\n"
            "  in func 0x%08X, last import %s\n",
            g_eax, g_ebx, g_ecx, g_edx, g_esi, g_edi, g_ebp, g_esp, g_fs_base,
            g_cur_func, g_cur_import ? g_cur_import : "(none)");
    fprintf(stderr, "  recent indirect calls (target <- from):\n");
    for (uint32_t i = 0; i < 8 && i < g_icall_count; i++) {
        uint32_t k = (g_icall_trace_idx - 1 - i) & (ICALL_TRACE_SIZE - 1);
        const char *nm = hle_name(g_icall_trace[k]);
        fprintf(stderr, "    0x%08X <- 0x%08X%s%s\n", g_icall_trace[k], g_icall_from[k], nm ? "  " : "", nm ? nm : "");
    }
}

void recomp_unresolved(const char *kind, uint32_t va, uint32_t from) {
    const char *shim = hle_name(va);
    ff6_log("STOP: %s to unlifted VA 0x%08X from func 0x%08X%s%s%s", kind, va, from,
            shim ? " (shim " : "", shim ? shim : "", shim ? ")" : "");
    dump_regs();
    ff6_exit(90);
}

/* No unimplemented site is reachable (2026-12-04 triage, docs/NOTES.md). The real instructions
 * among them are SSE4.1 (pmulld in FF6.exe at 0x0041F4BA/0x0041F4C9, pmaxuw in ftgl from
 * 0x10132525), on vector paths behind the CRTs' `cmp __isa_available, 2`, which is set only on
 * SSE4.2. The cpuid answer (ff6_guest_cpuid, portable_guest.h) keeps leaf 1's ECX at 0: do not
 * advertise SSE3 or later there. Every other site is data decoded as code. */
void recomp_unimpl(uint32_t va, const char *what) {
    ff6_log("STOP: unimplemented '%s' at 0x%08X", what, va);
    dump_regs();
    ff6_exit(91);
}

void recomp_hook(uint32_t va) {
    ff6_log("STOP: hook site 0x%08X has no handler", va);
    dump_regs();
    ff6_exit(92);
}

void recomp_dump_trace(const char *why) {
    ff6_log("trace dump: %s", why ? why : "");
    dump_regs();
}
