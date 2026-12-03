/*
 * ff6_jni.c - the launcher's native helpers (the game itself is libff6game.so, :game process).
 *
 * buildInfo():        what this library is built for.
 * probeGuestMemory(): can this process map FF6.exe's image at its own address? The flat-memory
 *                     model (guest VA == host VA) needs 0x00400000-0x01E14000 free in the low
 *                     4 GB, and a guest heap arena above it (ff6_boot.c: 0x20000000-0x70000000,
 *                     moved to a free gap when taken). ART places its own heap in low memory
 *                     (Android 16: 0x02000000), so this is checked on every device, not assumed.
 */
#include <jni.h>
#include <stdio.h>
#include <string.h>
#include <errno.h>
#include <sys/mman.h>
#include <android/log.h>

#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif

#define TAG "AtmaRecomp"

JNIEXPORT jstring JNICALL
Java_com_ff6recomp_NativeCore_buildInfo(JNIEnv *env, jclass cls) {
    (void)cls;
    char buf[256];
    snprintf(buf, sizeof buf, "native core: %s, clang %s\ngame core: libff6game.so (the lifted FF6.exe), started by Play",
#if defined(__aarch64__)
             "arm64-v8a",
#else
             "not arm64",
#endif
             __clang_version__);
    return (*env)->NewStringUTF(env, buf);
}

/* Reserve [addr, addr+size) exactly, without replacing anything; report and release. */
static int probe_range(char *out, size_t cap, const char *what, uintptr_t addr, size_t size) {
    void *p = mmap((void *)addr, size, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
    int ok = (p != MAP_FAILED && (uintptr_t)p == addr), err = errno;
    if (p != MAP_FAILED) munmap(p, size);
    /* EEXIST: part of the range is mapped in this (launcher) process. The game process lays out
     * its own memory and moves the heap to a free gap if needed (ff6_boot.c). */
    int n = snprintf(out, cap, "%s 0x%08lx-0x%08lx: %s\n", what, (unsigned long)addr,
                     (unsigned long)(addr + size),
                     ok ? "free" : p != MAP_FAILED ? "taken (moved)"
                        : err == EEXIST ? "partly in use here (the game process picks a free gap)" : strerror(err));
    __android_log_print(ok ? ANDROID_LOG_INFO : ANDROID_LOG_WARN, TAG, "%s", out);
    return n > 0 ? n : 0;
}

JNIEXPORT jstring JNICALL
Java_com_ff6recomp_NativeCore_probeGuestMemory(JNIEnv *env, jclass cls) {
    (void)cls;
    char buf[512];
    size_t n = 0;
    n += probe_range(buf + n, sizeof buf - n, "FF6.exe image", 0x00400000u, 0x01A14000u);
    n += probe_range(buf + n, sizeof buf - n, "guest heap arena (1.25 GB)", 0x20000000u, 0x50000000u);
    return (*env)->NewStringUTF(env, buf);
}
