/*
 * guest_shift.h - force-included after portable_guest.h into the generated C of the shifted build.
 *
 * Normally a guest address is a host address, so FF6.exe needs 0x00400000-0x01E14000 free in the
 * process. Some devices already use it (issue #13: a larger Java heap limit moves ART's spaces
 * there). The shifted build (tools/build_on_device.py, FF6_GUEST_SHIFT=1) compiles the same lifted C
 * with guest memory at 64 GiB, where Android maps nothing.
 *
 * The base is a multiple of 4 GiB, so a host pointer into guest memory truncated to 32 bits is
 * still its guest address (GVA, RETP). It is a constant here, so a guest access needs no load of
 * g_mem_base; the engine sets g_mem_base to the same value from ff6_guest_base (ff6_boot.c).
 * This file is not in the kit's compile key: the normal build does not use it.
 */
#ifndef FF6_GUEST_SHIFT_H
#define FF6_GUEST_SHIFT_H
#ifdef RECOMP_FLAT_MEMORY
#error "the shifted build must not define RECOMP_FLAT_MEMORY"
#endif
#define FF6_GUEST_BASE 0x1000000000ull
#undef ADDR
#define ADDR(va) ((uintptr_t)(uint32_t)(va) + (uintptr_t)FF6_GUEST_BASE)
__attribute__((weak, used, visibility("hidden"))) extern const uint64_t ff6_guest_base = FF6_GUEST_BASE;
#endif
