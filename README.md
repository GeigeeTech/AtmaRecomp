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
- A pre-game mod launcher with Atma Weapon's presets, gameplay and graphics options, and
  arrangements for the game's 75 songs. Import the catalog once and install your selection on Android.
- Atma Weapon's mods applied without changing your game folder, including `.7z` and `.zip` archives
  layered in the installer's order, code patches to `FF6.exe` (Defilter, Sane UI, sprint shoes and more),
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
| M4 Mods | Atma Weapon launcher, downloads and mod loading implemented. Companion features in progress. |
| M5 Launcher | On-device build from the Steam folder |
| M6 Polish | to do: save states, frame rate, controller mapping, achievements |

[docs/ROADMAP.md](docs/ROADMAP.md) has each milestone's checks; [docs/NOTES.md](docs/NOTES.md)
is the engineering log.

## Playing

The APK contains the launcher and build tools. The first **Play** lifts `FF6.exe`, `msvcp120.dll`,
and `ftgl.dll` from your selected Steam folder and compiles them on the Android device. Later
launches reuse the result. A newly selected executable code patch can trigger a rebuild.

1. Install the APK on an arm64 Android device (Android 10 or later).
2. On the first launch, copy your Steam `Final Fantasy 6` folder to the device and use **Choose
   game folder**. Use the Steam folder with `FF6.exe`, `main.obb`, `msvcp120.dll`, and `ftgl.dll`.
   The supported `FF6.exe` has SHA-1 `235bc6bf...`.
   Developer shortcut: `adb push` the folder to `/sdcard/Android/data/com.ff6recomp/files/game`.
3. The launcher includes an Atma Weapon catalog. Import a `URLs.ini` to replace it or import
   the 2026.2.2 release ZIP to see its preview pictures.
4. Choose a preset and compare its sprites with the original. Press **Next** to customize or
   **Skip customization** to go straight to the Play page. **Play** prepares the selected mods
   and builds the game the first time. This took about eight minutes on the AYN Thor. You can
   turn off both displays during the build. The game opens when you return to the launcher.
   Canceled builds reuse completed work when you press **Play** again. **Game Files** shows
   the latest build and game logs.

## Mods

1. Open **Manage mods → Catalog → Import file** and choose the [Atma Weapon 2026 ZIP](https://www.nexusmods.com/finalfantasy6/mods/2?tab=files)
   for download links and preview images. You can also import `URLs.ini` for just the links or
   the Atma Weapon 2026.2.2 installer for just the images.
2. Choose **Remastered**, **Classic (SNES)**, or **Create your own**. You can change sprites, portraits,
   textures, interface, gameplay options, and each song's arrangement. Choices such as Celes Scene
   Restoration include every required patch. Highlight a visual option to compare it with the
   original Steam version. **Use selection** saves the highlighted choice.
3. Choose **Install selection**. The launcher downloads missing files from the catalog and reuses
   files already on the device. **Add mod file** imports a local archive or patch. If you press **Play**
   with missing files, **Install and play** completes setup before the game starts.

Archives are unpacked once and loaded in Atma Weapon's order. The launcher patches a copy of the
ROM from `main.obb`, and the game applies executable patches to its mapped image. Windows-specific
utilities, launcher tweaks, and ReShade require the PC installer.

## Second screen

On the AYN Thor (and other devices with a second display) the bottom screen shows the companion
while the game runs. The four tabs sit below the selected view. The controller stays with the
game while you touch the companion. Turn it off with **Second screen** under **Play**.

- **Map** follows your position and heading on the route you have explored this session.
  Drag to pan, pinch to zoom, and tap **Recenter** to follow the party again.
- **Party** shows HP, MP, and status. Tap a member to see their stats, equipment, and Esper.
- **Item** shows your inventory quantities and gil.
- **Journal** lists places visited this session. Tap a place to revisit its route on the map.

## Building

Windows, with the Android SDK, NDK 28.2.13676358, CMake 3.31.6, JDK 17, and Python 3.11 or later.
The build uses no Steam game files on the PC.

```powershell
.\tools\setup.ps1
python tools\prepare_device_kit.py
cd android
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

The kit takes LLVM, Python, Capstone, and the Android sysroot from the pinned, checksum-verified
[FF7Recomp v2.0.10 release](https://github.com/bhuiyah/ff7-recomp-android/releases/tag/v2.0.10).
Run `tools/prepare_device_kit.py` again after changing the runtime or lift tools. For local debugging
with an existing three-module `gen/`, `assembleDebug -Pff6DesktopLift` embeds that desktop lift.
The desktop-lift APK contains code generated from your copy of the game and is for private use.

The app icon and the banner above come from `tools/ff6_icon.py`.

## Known limitations

- Only the current Steam `FF6.exe` (SHA-1 above) is supported.
- Tested on the AYN Thor only.
- The companion map shows your explored route. Floor plans and a dedicated battle view are pending.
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
