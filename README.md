# AtmaRecomp

FINAL FANTASY VI (PC, the 2015 Steam release) statically recompiled from its 32-bit x86
`FF6.exe` to native ARM64 Android, with an Atma Weapon-style mod launcher. Built for the AYN Thor
(dual screen), and meant to run on other Android handhelds and phones.

> **This repository contains no game code or data.** You need your own copy of FINAL FANTASY VI
> (the 2015 Steam release, app 382900). The code that runs the game is generated from **your**
> `FF6.exe`; nothing derived from the game is published here.
> Not affiliated with or endorsed by Square Enix. FINAL FANTASY is a trademark of Square Enix.

<p align="center"><img src="docs/images/second-screen.jpg" width="620" alt="The AYN Thor's bottom screen while AtmaRecomp runs, in the Narshe Mines: a header with the place, play time, gil and the journal; tabs for Overview, Party, Map, Items, Key items and Extras; the party with portraits, levels and HP and MP bars; one member's stats and equipment; and a row of buttons: Menu, Save, Load, Battle speed, No battles, Auto: Off"></p>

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
- Sound through AAudio and the device's controller: A confirms, B cancels, Y opens the menu,
  X shows the hint. In a battle, X switches Auto Battle and R3 steps the battle speed: 1×, 2×,
  3×, 4×, then back to 1×. A notice in the corner shows the new speed.
- On-screen touch controls in the game's window style for devices without a controller.
- Saves: the five numbered files, Quicksave and Continue, kept in `userdata/` next to your game
  files (Steam Cloud is a local folder).
- Save states from the second screen.
- An autosave every minute of play, only where the game would let you open its menu. It goes
  into its own file, so your Continue slot and numbered files are never touched.
- Widescreen (16:9) on the field and the world map. Battles and menus keep the game's 3:2.
- Random battles at None, Half, Normal or Double the game's rate.
- A pre-game mod launcher with Atma Weapon's presets, gameplay and graphics options, and
  arrangements for the game's 75 songs. Import the catalog once and install your selection on Android.
- Atma Weapon's mods applied without changing your game folder, including `.7z` and `.zip` archives
  layered in the installer's order, code patches to `FF6.exe` (Defilter, Sane UI, sprint shoes and more),
  and its ROM patches (Nightmare, difficulty, Celes restoration).
- Auto battle: the game's own Auto Battle, switched with X in a battle or from the second
  screen. It stays on from battle to battle until you turn it off, and plays battles at 4×.
- On a dual-screen device, a second screen with the party live: levels, HP and MP, status, gil
  and steps, and a deck of buttons (Menu, Save, Load, Battle speed, Battles, Auto).

## Status

| Milestone | |
|---|---|
| M0 Lift | ✅ every function of `FF6.exe` (19,194) lifted to C, compiling for ARM64 |
| M1 Boot | ✅ the lifted exe runs on Android to its main loop |
| M2 Display | ✅ the title screen renders (gl4es on GLES) |
| M3 Playable | ✅ new game into the Narshe mines with sound, saves and the Thor's controller |
| M4 Mods | Atma Weapon launcher, downloads and mod loading implemented. Companion features in progress. |
| M5 Launcher | ✅ the game builds on the device from your Steam folder |
| M6 Polish | Save states, autosave, widescreen, battle speed, random-battle rates, touch controls, Auto battle, frame rate, controller buttons, a full Settings page and in-game settings done. To do: achievements |

[docs/ROADMAP.md](docs/ROADMAP.md) has each milestone's checks; [docs/NOTES.md](docs/NOTES.md)
is the engineering log.

## Playing

The APK contains the launcher and build tools. The first **Play** lifts `FF6.exe`, `msvcp120.dll`,
and `ftgl.dll` from your selected Steam folder and compiles them on the Android device. Later
launches reuse the result. A newly selected executable code patch can trigger a rebuild.

1. Install the APK on an arm64 Android device (Android 10 or later).
2. Copy your whole Steam `Final Fantasy 6` folder to the device. That includes `FF6.exe`,
   `main.obb`, `msvcp120.dll`, `ftgl.dll`, and the loose `obb/font/` files.
   The supported `FF6.exe` has SHA-1 `235bc6bf...`.
   Developer shortcut: `adb push` the folder to `/sdcard/Android/data/com.ff6recomp/files/game`.
3. The first launch walks you through setup in three steps:
   - **Game folder:** choose the folder you copied.
   - **Preset:** pick one of Atma Weapon's presets, or **Customize mods** to go through the
     option groups one at a time. The catalog and its preview pictures come with the app.
   - **Play:** see what Play will do.
4. Press **Play**. It downloads the mods you chose that are not on the device yet, then builds
   the game. The build happens once and takes 4 to 5 minutes on the AYN Thor. When it starts,
   choose how it runs:
   - **Fast** (about 4 minutes) uses every processor core and keeps the screen on.
   - **Screen off** (about 5 minutes) is slower and keeps the screen off. When it finishes, the
     game waits for you to press **Start**.

   A canceled build reuses the work already done when you press **Play** again. Later launches
   take a few seconds.

While you play, the game shows **Saved** in the corner after each autosave. With no input for
three minutes, the screens are allowed to turn off (Settings → Screens turn off).

**Settings while you play.** Swipe in from the left or right edge of the screen, or press L3, and
the game pauses under a settings panel:
- battle speed, random battles, autosave, game volume, frame rate counter, screens turn off, and
  the touch controls;
- each change applies at once and is kept for the next time;
- **Resume** (or B, Start, L3, a tap beside the panel, another swipe) carries on;
- **Leave game** autosaves first when the game could save there, then returns to the launcher.
  In a battle or a scene it says that progress since the last save is lost.

A tab at the right edge shows the swipe until you have opened the panel once. Resolution, aspect
ratio and controller buttons stay in the launcher's Settings, because they need a restart.

## Launcher

- **Mods Options** and **Downloaded Mods:** see [Mods](#mods).
- **Save States:** start the game from any save: the game's own saves, the autosave, or a save
  state from the second screen. Save states can be deleted here. The game opens on the save in
  about 4 s, behind a quiet "Loading your save" screen that names it.
- **Settings:** each row says what it does. ◀ ▶ change the value; A opens the list of choices.
  Changes apply the next time the game starts.
  - **Display:** Aspect ratio (Original 3:2, Widescreen 16:9 or Fill screen), Resolution (Lowest
    to Full; lower is cooler and easier on the battery), Frame rate counter, Screens turn off
    (after 3, 10 or 30 minutes without input, or Never).
  - **Controls:**
    - **Controller buttons** opens its own page. Pick a game function (Confirm, Cancel,
      Hint/Auto battle, Menu, L, R, Start, Select, Battle speed), then press the button you want
      for it; the two buttons swap. **Standard layout** puts them all back.
    - **Touch controls** (Without a controller, Always or Never), with their size, opacity and
      vibration.
  - **Gameplay:** Battle speed to start with (1× to 4×), Random battles (None, Half, Normal or
    Double), Autosave (every minute, 5 or 10 minutes, or Off).
  - **Sound:** Game volume, under the system volume.
  - **Second screen:** Companion on or off.
  - **Launcher:** Menu wallpaper, Notifications, and Restore default settings (mods and saves
    stay).
- **Game Files:**
  - **Choose game folder**, **Run setup again** and **Repair game files**.
  - **Download build log** and **Download game log**.

## Mods

The app ships with the [Atma Weapon 2026](https://www.nexusmods.com/finalfantasy6/mods/2?tab=files)
catalog (its download links) and the 2026.2.2 preview pictures, so there is nothing to import.

1. Open **Mods Options**. Its tabs follow the installer:
   - **Presets:** Remastered or Classic (SNES).
   - **Mod groups:** sprites, portraits, textures, interface and gameplay options.
   - **Music:** each song's arrangement.
   - **Other mods.**

   Choices such as Celes Scene Restoration include every required patch. Highlight a visual
   option to compare it with the original Steam version. **Use selection** saves the
   highlighted choice.
2. Choose **Install selection**. The launcher downloads missing files from the catalog and
   reuses files already on the device.
   - **To download** lists what is still missing.
   - **Add mod file** imports a local archive or patch.
   - **Install and play** finishes the setup, then starts the game.
3. **Downloaded Mods** shows only the files on the device. **Delete mods** removes them.

Archives are unpacked once and loaded in Atma Weapon's order. The launcher patches a copy of the
ROM from `main.obb`, and the game applies executable patches to its mapped image. Windows-specific
utilities, launcher tweaks, and ReShade require the PC installer.

## Second screen

On the AYN Thor (and other devices with a second display) the bottom screen shows the companion
while the game runs. The controller stays with the game while you touch the companion. Turn the
companion off with **Settings → Second-screen companion**.

The companion has four parts:
- **Header:** where you are, play time, gil, and the journal book.
- **Party:** down the left side with HP and MP. **«** hides it.
- **Tabs:** six pages beside the party.
- **Deck:** a row of buttons along the bottom.

The tabs:
- **Overview** changes with where you are:
  - **In a battle:** the battle menu by touch: commands, lists, targets, and OK and Back.
  - **On the world map:** the map.
  - **In towns and dungeons:** your items. Tap one, then who gets it, and the game uses it.
- **Party:** tap a member to see their stats, equipment and Esper.
- **Map:** follows your position and heading on the route you have explored this session.
  Drag to pan, pinch to zoom, and tap **Recenter** to follow the party again.
- **Items** and **Key items.**
- **Extras:** battle speed (1× to 4×), random battles, and the collections the game keeps: Espers,
  Bushido, Blitzes, Lores, Rages and Dances.

The journal book lists places visited this session. Tap a place to see its route on the map.

The deck:
- **Menu** opens the game's menu.
- **Save** keeps a save state. It works only where the game would let you open its menu.
- **Load** returns to the latest save state.
- **Battle speed** steps the battle speed (1×, 2×, 3×, 4×), like R3, and shows the current one.
- **Battles** cycles the random-battle rate for this session.
- **Auto** turns the game's Auto Battle on or off, in or out of battle. It always matches the
  game's own Auto Battle button.

## Building

Windows, with the Android SDK, NDK 28.2.13676358, CMake 3.31.6, JDK 17, and Python 3.11 or later.
The build uses no Steam game files on the PC.

```powershell
.\tools\setup.ps1
python tools\prepare_device_kit.py
cd android
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\AtmaRecomp-debug.apk
```

The kit takes LLVM, Python, Capstone, and the Android sysroot from the pinned, checksum-verified
[FF7Recomp v2.0.10 release](https://github.com/bhuiyah/ff7-recomp-android/releases/tag/v2.0.10).
Run `tools/prepare_device_kit.py` again after changing the runtime or lift tools. For local debugging
with an existing three-module `gen/`, `assembleDebug -Pff6DesktopLift` embeds that desktop lift.
The desktop-lift APK contains code generated from your copy of the game and is for private use.

## Known limitations

- Only the current Steam `FF6.exe` (SHA-1 above) is supported.
- Tested on the AYN Thor only.
- Widescreen has been checked on town and dungeon maps. The world map, map edges and sprites at
  the sides are still being checked.
- The companion map shows your explored route. Floor plans are pending.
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
