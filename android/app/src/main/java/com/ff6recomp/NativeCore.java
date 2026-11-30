package com.ff6recomp;

/** JNI entry points of libff6recomp.so (src/main/cpp/ff6_jni.c). */
final class NativeCore {
    static {
        System.loadLibrary("ff6recomp");
    }

    private NativeCore() {}

    static native String buildInfo();

    static native String probeGuestMemory();
}
