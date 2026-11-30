# FF6Recomp

FINAL FANTASY VI (the 2015 Steam release) statically recompiled from its 32-bit x86 `FF6.exe` to
native ARM64 Android, with an Atma Weapon-style mod launcher.

**Status: A0 (APK shell) runs; M0 (lift) in progress.** The APK installs and runs its launcher
(game import and verification, Atma Weapon's mod catalog); the game itself does not run yet. See [docs/ROADMAP.md](docs/ROADMAP.md) for the
milestones and [docs/NOTES.md](docs/NOTES.md) for the engineering log.

## How it works
Built the way [FF7Recomp](https://github.com/bhuiyah/ff7-recomp-android) is:
- [pcrecomp](https://github.com/sp00nznet/pcrecomp)'s `lift32` translates every function of the
  player's `FF6.exe` to C (x86 registers as globals, the guest stack in memory, lazy flags).
- The exe is mapped at its own address (0x400000) in the low 4 GB of the ARM64 process, so guest
  pointers are host pointers.
- Each Windows DLL the game imports (SDL2, OpenGL 1.x, XAudio2, the VS2013 C runtime, Steam) is
  answered by native code on Android.
- The game's own code reads `main.obb`; mods are served through the game's loose-file path
  (`obb/...`), the way Atma Weapon and FFVI_Explore's "modding mode" use it on PC.

## You must own the game
No game code or data is in this repository or in any release. The recompiled code is generated
from your own `FF6.exe` (SHA-1 `235bc6bfaa4950c3fb2e8c1ab70509fd6258e359`) on your own device.

## Building (M0)
Windows, with the Android NDK (28.2) and Python 3:
```powershell
.\tools\setup.ps1                                   # pcrecomp + patches, .venv
.\.venv\Scripts\python.exe -I tools\ff6_seeds.py <FF6.exe> config\seeds.json
.\.venv\Scripts\python.exe -I tools\run_lift.py catalog <FF6.exe> config\seeds.json analysis\catalog.json
.\.venv\Scripts\python.exe -I tools\run_lift.py lift <FF6.exe> analysis\catalog.json gen
.\.venv\Scripts\python.exe -I tools\compile_check.py
```

## Building and running the APK
```powershell
cd android
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```
Needs an arm64 Android device (Android 10+), or an Android 11+ x86_64 emulator image (these run
arm64 apps through ARM translation). In the app, **Import Steam folder** takes your copied
`Final Fantasy 6` folder; **Import URLs.ini** takes Atma Weapon's catalog. Developer shortcut:
`adb push` the game folder to `/sdcard/Android/data/com.ff6recomp/files/game` and `URLs.ini` to
`/sdcard/Android/data/com.ff6recomp/files/atma/`.

## Credits and licence
GPL-3.0 (see LICENSE). Built on pcrecomp (MIT), FF7Recomp (GPL-3.0) and its pcrecomp patches,
nfsu2-recompiled (MIT). Atma Weapon, FFVI_Explore and the mods are their authors' work; none of
it is redistributed here.
