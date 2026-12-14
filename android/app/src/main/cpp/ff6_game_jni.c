/*
 * ff6_game_jni.c - entry of libff6game.so, loaded only in the ":game" process (GameActivity, an
 * SDLActivity). SDL's thread calls SDL_main(argc, argv) with argv[1] = the game folder,
 * argv[2] = the log file and argv[3] = the mod profile (src/host/ff6_mods.c; "" for none):
 *   - stdout/stderr go to the log (the launcher shows its last lines after the run; GameActivity
 *     shows it live until the first frame);
 *   - fatal signals (a fault in lifted code or the runtime, abort() from hle_fatal) are logged
 *     with the guest state and end the process with an exit code instead of a crash dialog;
 *     ART's own handlers run first (libsigchain), so managed-code faults are unaffected;
 *   - the boot runs on its own thread with a 256 MB host stack (lifted code nests deeply), and
 *     the process ends when it returns or stops. A run is one process.
 */
#define _GNU_SOURCE
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>
#include "recomp_types.h"
#include "ff6_boot.h"
#include "ff6_cheats.h"
#include "ff6_hle.h"
#include <jni.h>

JNIEXPORT void JNICALL Java_com_ff6recomp_GameActivity_nativeCheats(
        JNIEnv *env, jclass clazz, jintArray values) {
    (void)clazz;
    if (!values || (*env)->GetArrayLength(env, values) != CHEAT_WORDS) return;
    jint config[CHEAT_WORDS];
    (*env)->GetIntArrayRegion(env, values, 0, CHEAT_WORDS, config);
    if (!(*env)->ExceptionCheck(env)) ff6_cheats_set(config);
}

JNIEXPORT void JNICALL Java_com_ff6recomp_GameActivity_nativeTouchButtons(
        JNIEnv *env, jclass clazz, jint buttons) {
    (void)env;
    (void)clazz;
    ff6_set_touch_buttons(buttons);
}

/* The second-screen companion's snapshot (src/host/ff6_companion.c), polled by its view. Bytes,
 * not a jstring: names come from game memory, and NewStringUTF aborts on invalid UTF-8. */
JNIEXPORT jbyteArray JNICALL Java_com_ff6recomp_GameActivity_nativeCompanionState(
        JNIEnv *env, jclass clazz) {
    (void)clazz;
    char buf[16384];                                /* the save worker also polls this snapshot */
    int n = ff6_companion_state(buf, sizeof buf);
    if (n < 0) n = 0;
    if (n >= (int)sizeof buf) n = sizeof buf - 1;
    jbyteArray a = (*env)->NewByteArray(env, n);
    if (a) (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *)buf);
    return a;
}

/* The companion's commands (battle speed, random battles, Save), applied on the next game frame. */
JNIEXPORT jint JNICALL Java_com_ff6recomp_GameActivity_nativeCompanionSet(
        JNIEnv *env, jclass clazz, jint what, jint value) {
    (void)env;
    (void)clazz;
    return ff6_companion_set(what, value);
}

JNIEXPORT jint JNICALL Java_com_ff6recomp_GameActivity_nativeCompanionLoad(
        JNIEnv *env, jclass clazz, jbyteArray slot) {
    (void)clazz;
    jsize size = (*env)->GetArrayLength(env, slot);
    jbyte *data = (*env)->GetByteArrayElements(env, slot, NULL);
    if (!data) return 0;
    int request = ff6_companion_load((const unsigned char *)data, size);
    (*env)->ReleaseByteArrayElements(env, slot, data, JNI_ABORT);
    return request;
}

JNIEXPORT jboolean JNICALL Java_com_ff6recomp_GameActivity_nativeCompanionCancelLoad(
        JNIEnv *env, jclass clazz, jint request) {
    (void)env;
    (void)clazz;
    return ff6_companion_cancel_load(request) ? JNI_TRUE : JNI_FALSE;
}

/* How many autosaves the game has written: the game screen's "Saved" notice. */
JNIEXPORT jint JNICALL Java_com_ff6recomp_GameActivity_nativeAutosaves(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return ff6_companion_autosaves();
}

/* The chosen battle speed (1-4), with 0x100 set while Auto is on (it plays at 4x). */
JNIEXPORT jint JNICALL Java_com_ff6recomp_GameActivity_nativeBattleSpeed(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return ff6_battle_speed() | (ff6_battle_auto_enabled() ? 0x100 : 0);
}

/* 1 while the game wants the on-screen keyboard (a name screen). */
JNIEXPORT jboolean JNICALL Java_com_ff6recomp_GameActivity_nativeTextInputActive(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return ff6_text_input_active() ? JNI_TRUE : JNI_FALSE;
}

/* The chosen game speed (1-4): the field and the world map. */
JNIEXPORT jint JNICALL Java_com_ff6recomp_GameActivity_nativeGameSpeed(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return ff6_game_speed();
}

JNIEXPORT jint JNICALL Java_com_ff6recomp_GameActivity_nativeEncounterRate(JNIEnv *env, jclass clazz) {
    (void)env; (void)clazz;
    return ff6_encounter_rate();
}

/* Frames shown per second in tenths: the launcher's frame rate counter. */
JNIEXPORT jint JNICALL Java_com_ff6recomp_GameActivity_nativeFrameRate(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return ff6_frame_rate_x10();
}

/* The in-game settings panel (GameActivity). */
JNIEXPORT void JNICALL Java_com_ff6recomp_GameActivity_nativePause(JNIEnv *env, jclass clazz, jboolean on) {
    (void)env;
    (void)clazz;
    ff6_pause(on ? 1 : 0);
}

JNIEXPORT void JNICALL Java_com_ff6recomp_GameActivity_nativeAudioBackground(
        JNIEnv *env, jclass clazz, jboolean on) {
    (void)env;
    (void)clazz;
    ff6_audio_background(on ? 1 : 0);
}

JNIEXPORT void JNICALL Java_com_ff6recomp_GameActivity_nativeSetVolume(JNIEnv *env, jclass clazz, jint percent) {
    (void)env;
    (void)clazz;
    ff6_audio_volume(percent);
}

JNIEXPORT void JNICALL Java_com_ff6recomp_GameActivity_nativeSetAutosave(JNIEnv *env, jclass clazz, jint minutes) {
    (void)env;
    (void)clazz;
    ff6_autosave_minutes(minutes);
}

JNIEXPORT void JNICALL Java_com_ff6recomp_GameActivity_nativeLeaveSave(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    ff6_leave_save();
}

JNIEXPORT jint JNICALL Java_com_ff6recomp_GameActivity_nativeLeaveState(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return ff6_leave_state();
}

JNIEXPORT void JNICALL Java_com_ff6recomp_GameActivity_nativeCancelLeaveSave(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    ff6_cancel_leave_save();
}

JNIEXPORT jboolean JNICALL Java_com_ff6recomp_GameActivity_nativeCanSave(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return ff6_companion_can_save() ? JNI_TRUE : JNI_FALSE;
}

static char g_game_dir[1024], g_mods_profile[1024];

static const char *signame(int sig) {
    switch (sig) {
        case SIGSEGV: return "SIGSEGV (bad memory access)";
        case SIGBUS:  return "SIGBUS";
        case SIGILL:  return "SIGILL";
        case SIGFPE:  return "SIGFPE";
        case SIGABRT: return "SIGABRT (runtime stop, see the line above)";
        default:      return "signal";
    }
}

static void on_fatal(int sig, siginfo_t *si, void *uc) {
    (void)uc;
    dprintf(2, "[ff6] STOP: %s at address %p\n"
               "  in lifted func 0x%08X; eax=%08X ebx=%08X ecx=%08X edx=%08X esi=%08X edi=%08X ebp=%08X esp=%08X\n",
            signame(sig), si ? si->si_addr : 0, g_cur_func, g_eax, g_ebx, g_ecx, g_edx, g_esi, g_edi, g_ebp, g_esp);
    /* the top of the guest stack: return addresses there name the callers */
    if (g_esp >= 0x02000000u && g_esp < 0x7FFFFF00u) {
        const uint32_t *sp = (const uint32_t *)(uintptr_t)g_esp;
        dprintf(2, "  guest stack:");
        for (int i = 0; i < 24; i++) dprintf(2, "%s%08X", i % 8 ? " " : "\n    ", sp[i]);
        dprintf(2, "\n");
    }
    __android_log_print(ANDROID_LOG_ERROR, "AtmaRecomp", "STOP: %s in lifted func 0x%08X", signame(sig), g_cur_func);
    _exit(sig == SIGABRT ? 93 : 94);
}

static void install_signal_handlers(void) {
    static const int sigs[] = {SIGSEGV, SIGBUS, SIGILL, SIGFPE, SIGABRT};
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_sigaction = on_fatal;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);
    for (unsigned i = 0; i < sizeof sigs / sizeof sigs[0]; i++) sigaction(sigs[i], &sa, NULL);
}

static void *game_thread(void *arg) {
    (void)arg;
    static char altstack[1 << 16];               /* the handler runs even after a stack overflow */
    stack_t ss = {.ss_sp = altstack, .ss_size = sizeof altstack, .ss_flags = 0};
    sigaltstack(&ss, NULL);
    int rc = ff6_boot_and_run(g_game_dir, g_mods_profile);
    ff6_exit(rc);
    return NULL;
}

/* SDL_main: SDLActivity looks it up by name in the last library it loads (this one). */
__attribute__((visibility("default"))) int SDL_main(int argc, char *argv[]) {
    if (argc < 3) {
        __android_log_print(ANDROID_LOG_ERROR, "AtmaRecomp", "SDL_main: expected the game folder and the log path");
        return 1;
    }
    snprintf(g_game_dir, sizeof g_game_dir, "%s", argv[1]);
    if (argc > 3) snprintf(g_mods_profile, sizeof g_mods_profile, "%s", argv[3]);
    int fd = open(argv[2], O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd >= 0) {
        dup2(fd, 1);
        dup2(fd, 2);
        close(fd);
        setvbuf(stdout, NULL, _IOLBF, 0);
        setvbuf(stderr, NULL, _IONBF, 0);
    }
    ff6_log("AtmaRecomp game process starting");
    install_signal_handlers();

    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 256u << 20);
    pthread_t t;
    int err = pthread_create(&t, &attr, game_thread, NULL);
    pthread_attr_destroy(&attr);
    if (err) {
        ff6_log("could not start the game thread (error %d)", err);
        return 1;
    }
    pthread_join(t, NULL);              /* the game thread ends the process itself */
    return 0;
}
