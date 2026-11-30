/*
 * ff6_ole32.c - ole32.dll for FF6.exe: COM is used once, to create XAudio2 2.7
 * (CoCreateInstance(CLSID_XAudio2, ..., IID_IXAudio2)) in the sound start-up at 0x00417210.
 *
 * Until M3 brings XAudio2 on AAudio, CoCreateInstance answers "class not registered": the game's
 * own failure path then runs (the device pointer stays null and the function returns false), as
 * on a Windows PC without the DirectX runtime. FF6_NO_AUDIO_NOTE silences the log line.
 *
 * All three are WINAPI (__stdcall).
 */
#include <stdlib.h>
#include "ff6_hle.h"
#include "ff6_boot.h"

#define S_OK                 0x00000000u
#define REGDB_E_CLASSNOTREG  0x80040154u

static void o_CoInitializeEx(void) { RET(S_OK, 2); }          /* (reserved, dwCoInit) */
static void o_CoUninitialize(void) { RET(0, 0); }

/* (rclsid, pUnkOuter, dwClsContext, riid, ppv) */
static void o_CoCreateInstance(void) {
    const uint32_t *c = GPTR(A32(0));
    if (!getenv("FF6_NO_AUDIO_NOTE"))
        ff6_log("CoCreateInstance({%08X-%04X-%04X-...}): not available yet (XAudio2 comes with M3); "
                "the game continues without sound", c[0], c[1] & 0xFFFF, c[1] >> 16);
    if (A32(4)) *(uint32_t *)GPTR(A32(4)) = 0;
    RET(REGDB_E_CLASSNOTREG, 5);
}

const win32hle_shim ff6_ole32[] = {
    { "CoInitializeEx",   o_CoInitializeEx },
    { "CoUninitialize",   o_CoUninitialize },
    { "CoCreateInstance", o_CoCreateInstance },
    { 0, 0 }
};
