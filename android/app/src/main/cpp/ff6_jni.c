/*
 * ff6_jni.c - the launcher's native helpers (the game itself is libff6game.so, :game process).
 *
 * buildInfo():        what this library is built for.
 * gameRangeTaken():   does Android already use FF6.exe's own addresses here? The normal build
 *                     (guest address == host address) needs 0x00400000-0x01E14000 free in the low
 *                     4 GB. ART places its own spaces in low memory, so this is checked on every
 *                     device, not assumed: if taken, the shifted build (src/host/guest_shift.h)
 *                     is made instead (DeviceBuild.chooseLayout).
 * lowMemory():        what is mapped in low memory, for problem reports.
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

#define IMAGE_LO   0x00400000u
#define IMAGE_SIZE 0x01A14000u

/* Is part of FF6.exe's own range mapped in this (launcher) process? The game process is forked from
 * the same zygote, so ART's low mappings are the same there. Nothing is replaced. */
JNIEXPORT jboolean JNICALL
Java_com_ff6recomp_NativeCore_gameRangeTaken(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    void *want = (void *)(uintptr_t)IMAGE_LO;
    void *p = mmap(want, IMAGE_SIZE, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
    int err = errno;
    if (p != MAP_FAILED) munmap(p, IMAGE_SIZE);
    int taken = p == MAP_FAILED ? err == EEXIST : p != want;
    if (taken) __android_log_print(ANDROID_LOG_WARN, TAG, "FF6.exe's range is in use in this process");
    return taken ? JNI_TRUE : JNI_FALSE;
}

/* What this process has mapped below ART's boot image (near 0x70000000), for problem reports:
 * /proc/self/maps lines as "start-end name", neighbors with one name joined. */
JNIEXPORT jstring JNICALL
Java_com_ff6recomp_NativeCore_lowMemory(JNIEnv *env, jclass cls) {
    (void)cls;
    enum { MAX_LINES = 24 };
    char out[4096] = "", line[512], name[128] = "";
    size_t n = 0;
    int lines = 0;
    unsigned long long lo = 0, hi = 0;
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return (*env)->NewStringUTF(env, "");
    for (int more = 1; more;) {
        unsigned long long a = 0, b = 0;
        char now[128] = "";
        int at = 0;
        more = fgets(line, sizeof line, f) != NULL;
        if (more) {
            line[strcspn(line, "\n")] = 0;
            if (sscanf(line, "%llx-%llx %*s %*s %*s %*s %n", &a, &b, &at) < 2) continue;
            if (a >= 0x6E000000ull) more = 0;
            else snprintf(now, sizeof now, "%s", at > 0 && line[at] ? line + at : "(anonymous)");
            for (char *c = now; *c; c++) if ((unsigned char)*c < 32 || (unsigned char)*c > 126) *c = '?';
        }
        if (more && a == hi && hi && !strcmp(now, name)) { hi = b; continue; }
        if (hi && lines < MAX_LINES && n < sizeof out - 200) {
            n += (size_t)snprintf(out + n, sizeof out - n, "  0x%08llX-0x%08llX %s\n", lo, hi, name);
            lines++;
        }
        lo = a; hi = b;
        memcpy(name, now, sizeof name);
    }
    fclose(f);
    return (*env)->NewStringUTF(env, out);
}
