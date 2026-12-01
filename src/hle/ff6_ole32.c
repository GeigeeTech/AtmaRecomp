/*
 * ff6_ole32.c - ole32.dll for FF6.exe: COM is used once, to create XAudio2 2.7
 * (CoCreateInstance(CLSID_XAudio2, ..., IID_IXAudio2)) in the sound start-up at 0x00417210.
 *
 * All three are WINAPI (__stdcall).
 */
#include <stdlib.h>
#include <string.h>
#include "ff6_hle.h"
#include "ff6_boot.h"

#define S_OK                 0x00000000u
#define REGDB_E_CLASSNOTREG  0x80040154u
#define E_NOINTERFACE         0x80004002u
#define E_POINTER             0x80004003u
#define CLASS_E_NOAGGREGATION 0x80040110u

static void o_CoInitializeEx(void) { RET(S_OK, 2); }          /* (reserved, dwCoInit) */
static void o_CoUninitialize(void) { RET(0, 0); }

/* (rclsid, pUnkOuter, dwClsContext, riid, ppv) */
static void o_CoCreateInstance(void) {
    static const uint32_t xaudio_clsid[] = {0x5a508685, 0x4fbaa254, 0x249a829b, 0xaf0603b0};
    static const uint32_t xaudio_iid[] = {0x8bcf1f58, 0x45839fe7, 0xade2c68a, 0xbbc865c4};
    const uint32_t *c = GPTR(A32(0));
    const void *iid = GPTR(A32(3));
    uint32_t *out = GPTR(A32(4));
    const char *enabled = getenv("FF6_XAUDIO2");
    if (!out) RET(E_POINTER, 5);
    *out = 0;
    if (c && !memcmp(c, xaudio_clsid, sizeof xaudio_clsid) && (!enabled || strcmp(enabled, "0"))) {
        if (A32(1)) RET(CLASS_E_NOAGGREGATION, 5);
        if (!iid || memcmp(iid, xaudio_iid, sizeof xaudio_iid)) RET(E_NOINTERFACE, 5);
        RET(ff6_xaudio2_create(out), 5);
    }
    if (!getenv("FF6_NO_AUDIO_NOTE"))
        ff6_log("CoCreateInstance: class %08X unavailable", c ? c[0] : 0);
    RET(REGDB_E_CLASSNOTREG, 5);
}

const win32hle_shim ff6_ole32[] = {
    { "CoInitializeEx",   o_CoInitializeEx },
    { "CoUninitialize",   o_CoUninitialize },
    { "CoCreateInstance", o_CoCreateInstance },
    { 0, 0 }
};
