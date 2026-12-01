<p align="center"><img src="docs/images/banner.png" alt="FF6Recomp: FINAL FANTASY VI, native Android recomp. The app icon, a steampunk walker in iron and brass on a brass-rimmed base, ridden by a glowing pink-winged figure under falling snow"></p>

# FF6Recomp

FINAL FANTASY VI (PC, the 2015 Steam release) statically recompiled from its 32-bit x86
`FF6.exe` to native ARM64 Android, with an Atma Weapon-style mod launcher. Built for the AYN Thor
(dual screen), and meant to run on other Android handhelds and phones.

> **This repository contains no game code or data.** You need your own copy of FINAL FANTASY VI
> (the 2015 Steam release, app 382900). The code that runs the game is generated from **your**
> `FF6.exe`; nothing derived from the game is published here.
> Not affiliated with or endorsed by Square Enix. FINAL FANTASY is a trademark of Square Enix.

<p align="center"><img src="docs/images/second-screen.jpg" width="620" alt="The AYN Thor's bottom screen while FF6Recomp runs: gil and steps, the party with levels, HP and MP bars and their Magitek status, and a deck of buttons: Menu, Hint, Start, Touch pad, L, R, Cancel, Confirm"></p>

## Made with AI

**This project is being built with AI.** I wanted to play a modded FF6 on my AYN Thor, so I am
directing AI coding agents (Anthropic's Claude in Claude Code, and OpenAI's Codex) to build it.
The agents write essentially all of the code here: the recompilation pipeline, the Windows
runtime for Android, the launcher, the mod support and these docs. My part is deciding what to
build, testing each step on the Thor, and saying what works and what does not.

AI-written code is a real point of contention, so here it is up front:

- **It has not been reviewed line by line by an experienced human developer.** It runs on my
  Thor: the game boots, plays, saves and runs mods. Expect rough edges and bugs.
- **The hard parts were built by people.** pcrecomp, FF7Recomp, SDL, gl4es, Atma Weapon and
  every mod in its catalog are human work that this project stands on (see
  [Credits](#credits-and-licenses)). Please support those projects.
- **Reports and fixes are welcome,** from people and from people using AI tools.

If AI-made software is not something you want to run or contribute to, that is a fair choice,
and I would rather you know before you install it.

## What you get

- The game running natively: no emulation, no Wine. The Windows libraries it calls (SDL2,
  OpenGL 1.x, XAudio2, the VS2013 C/C++ runtime, Steam) are answered by native Android code.
- Sound through AAudio, the device's controller (A confirms, B cancels, Y opens the menu,
  X shows the hint), and on-screen touch controls for devices without one.
- Saves: the five numbered files, Quicksave and Continue, kept in `userdata/` next to your game
  files (Steam Cloud is a local folder).
- A launcher: import your Steam folder and Atma Weapon's `URLs.ini`, switch mods on and off by
  category, pick one of Atma Weapon's presets (Remastered, Classic (SNES), Create your own), and
  choose an arrangement for each of the game's 75 songs.
- Atma Weapon's mods applied without changing your game folder: `.7z` archives layered in the
  installer's order, its code patches to `FF6.exe` (Defilter, Sane UI, sprint shoes and more),
  and its ROM patches (Nightmare, difficulty, Celes restoration).
- On a dual-screen device, a second screen with the party live: levels, HP and MP, status, gil
  and steps, and a deck of buttons (Menu, Hint, Start, L, R, Cancel, Confirm, touch pad).

## Status

| Milestone | |
|---|---|
| M0 Lift | ✅ every function of `FF6.exe` (19,194) lifted to C, compiling for ARM64 |
| M1 Boot | ✅ the lifted exe runs on Android to its main loop |
| M2 Display | ✅ the title screen renders (gl4es on GLES) |
| M3 Playable | ✅ new game into the Narshe mines with sound, saves and the Thor's controller |
| M4 Mods | in progress: mods, patches, presets and music work; second screen in progress |
| M5 Launcher | to do: on-device build from your `FF6.exe`, downloads from the catalog |
| M6 Polish | to do: save states, frame rate, controller mapping, achievements |

[docs/ROADMAP.md](docs/ROADMAP.md) has each milestone's checks; [docs/NOTES.md](docs/NOTES.md)
is the engineering log.

## Playing

For now the APK is built on a PC from your own `FF6.exe` (see [Building](#building)), so it
contains code generated from your copy: **do not share your APK.** Building on the device, as
FF7Recomp does, is M5.

1. Install the APK on an arm64 Android device (Android 10 or later).
2. Copy your Steam `Final Fantasy 6` folder to the device and pick it with **Import Steam
   folder**. The launcher checks `FF6.exe`'s SHA-1 (`235bc6bf...`, the current Steam build).
   Developer shortcut: `adb push` the folder to `/sdcard/Android/data/com.ff6recomp/files/game`.
3. Press **Play**.

## Mods

Atma Weapon (the PC mod installer for this release) is never run: its behaviour was rebuilt
from its installer's tables.

1. **Import URLs.ini** from your Atma Weapon download: the launcher lists its 22 categories and
   584 files.
2. Put the mod archives (`.7z`) in `Android/data/com.ff6recomp/files/atma/Mods` and the patches
   (`.dif`, `.ips`) in `.../atma/Patches`. Downloading them from the launcher arrives with M5.
3. **Browse mods**: switch files on by category, apply a preset, or pick music song by song.
   Files of one option are alternatives (one title screen, one version of each song), as in the
   installer.
4. **Play** prepares the selection: archives are unpacked once, ROM patches are applied to a copy
   of the ROM from your `main.obb`, and code patches are applied in memory when the game starts.

## Second screen

On the AYN Thor (and other devices with a second display) the bottom screen shows the companion
panel while the game runs. It is a window that never takes focus, so the controller stays with
the game while you touch the panel. Turn it off with **Second screen** under **Play**.

## Building

Windows, with the Android SDK and NDK (28.2), JDK 17 and Python 3:
```powershell
.\tools\setup.ps1                                   # pcrecomp + patches, .venv
.\.venv\Scripts\python.exe -I tools\ff6_seeds.py <FF6.exe> config\seeds.json
.\.venv\Scripts\python.exe -I tools\run_lift.py catalog <FF6.exe> config\seeds.json analysis\catalog.json
.\.venv\Scripts\python.exe -I tools\run_lift.py lift <FF6.exe> analysis\catalog.json gen
.\.venv\Scripts\python.exe -I tools\compile_check.py
cd android
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```
`msvcp120.dll` and `ftgl.dll` from the game folder are lifted the same way as second and third
modules (`--prefix`; `ftgl.dll` from a copy rebased with `tools/ff6_rebase.py`), and Atma
Weapon's code patches as variants (`--manifests`). [docs/NOTES.md](docs/NOTES.md) has the
details. Everything generated (`gen/`, `analysis/`) is gitignored.

The app icon and the banner above come from `tools/ff6_icon.py`.

## Known limitations

- Only the current Steam `FF6.exe` (SHA-1 above) is supported.
- Tested on the AYN Thor only.
- Mods must be copied to the device by hand until downloads arrive (M5).
- The second screen does not show the location, play time, items or the battle yet.
- Achievements are not available.

## Credits and licenses

GPL-3.0 (see LICENSE). Built on:
- [pcrecomp](https://github.com/sp00nznet/pcrecomp) (MIT), the x86 lifter and Windows runtime.
- [FF7Recomp](https://github.com/bhuiyah/ff7-recomp-android) (GPL-3.0): its pcrecomp patches,
  lift driver and second-screen design.
- [nfsu2-recompiled](https://github.com/codepdbh/nfsu2-recompiled) (MIT).
- [SDL2](https://www.libsdl.org/) (zlib), [gl4es](https://github.com/ptitSeb/gl4es) (MIT),
  Apache Commons Compress (Apache-2.0) and XZ for Java.

Atma Weapon, FFVI_Explore, FF6ModManager and the mods are their authors' work; none of it is
redistributed here. FINAL FANTASY VI is © Square Enix.
