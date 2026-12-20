package com.ff6recomp;

/** JNI entry points of libff6recomp.so (src/main/cpp/ff6_jni.c). */
final class NativeCore {
    static {
        System.loadLibrary("ff6recomp");
    }

    private NativeCore() {}

    static native String buildInfo();

    /** Whether this process already uses FF6.exe's own addresses (the game's process is laid out alike). */
    static native boolean gameRangeTaken();

    /** What this process has mapped in low memory, a line each. */
    static native String lowMemory();
}
