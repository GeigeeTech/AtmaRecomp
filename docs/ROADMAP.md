# AtmaRecomp roadmap

Goal: FINAL FANTASY VI (Steam, 2015 PC release, app 382900) statically recompiled from its 32-bit
x86 `FF6.exe` to native ARM64 Android, shipped as one APK whose entry point is an Atma Weapon-style
mod launcher. Uses pcrecomp `lift32`, win32hle, flat guest memory and on-device compilation.

Pinned input: `FF6.exe` SHA-1 `235bc6bfaa4950c3fb2e8c1ab70509fd6258e359` (built 2015-12-21, VS2013).

## Rules
- The player's device lifts and builds its own Steam binaries. Only the function and block
  addresses in `config/catalog.json.gz` are committed.
- Fix the toolkit (a pcrecomp patch in `patches/pcrecomp/`), never the generated code.
- Every behaviour change gets an on/off environment switch; nothing falls back silently. An
  unimplemented import or instruction stops with its name.
- Ground truth is the original `FF6.exe` (plus Atma Weapon's mods) running on Windows.
- Atma Weapon's installer is never run. Its behaviour is reimplemented from its MSI tables and
  `URLs.ini` (see NOTES.md, 2026-11-30).

## Milestones

Every milestone is tested inside the APK on Android (APK-first): the launcher shell exists from
A0, and each piece of the game core links into `libff6recomp.so` as it lands.

| M | Name | Exit test |
|---|---|---|
| A0 ✅ | APK shell | `android/` builds an arm64 APK; on the device it verifies `FF6.exe`'s SHA-1, finds `main.obb`, reads Atma Weapon's `URLs.ini`, and probes the guest address range (2026-11-30, Android 15 emulator with ARM translation) |
| M0 ✅ | Lift | `FF6.exe` catalogued and lifted; every generated file compiles for `aarch64-linux-android` with no errors; lift statistics recorded below |
| M1 ✅ | Headless boot | The lifted exe, mapped at 0x400000, reaches `WinMain` and the main loop on Android with its imports resolved. |
| M2 ✅ | Display | GL 1.x on GLES2, the SDL2 shim for 32-bit structures, and `ftgl.dll`. The title screen renders on Android. |
| M3 ✅ | Playable | Controller, touch, AAudio and saves verified through the Narshe opening and mines. Whelk was outside the verified run. |
| M4 | Mods and companion | Android-compatible presets, downloads and mod loading work. Full companion maps and cutscene dimming remain open. |
| M5 ✅ | Launcher APK | Import the Steam folder and lift and build the game on the device |
| M6 | Polish | Save states, autosave, widescreen, battle speed, random-battle rates, touch controls, Auto battle, frame rate, controller buttons, Settings page, in-game settings; achievements stand-in |

## M0: lift ✅
- [x] Toolkit: pcrecomp @ 35548b8 + the initial 21 upstream patches (`tools/setup.ps1`).
- [x] Seeds from base relocations stored in data sections (`tools/ff6_seeds.py`).
- [x] `run_lift.py catalog` produced 19,189 functions in the first discovery run. The current
      `config/catalog.json.gz` has 19,194 FF6 functions plus the two DLL catalogs.
- [x] `run_lift.py lift` -> `gen/`: first lift 579 files / 48.2M lines, ~75% duplicates of one
      interpreter function; with case-label exclusions and shared regions: 103 files, 7.15M lines,
      364 MB, 0 failures (78 s).
- [x] Fold the remaining 34 large bodies into regions (group by covered range, merged block partition);
      see NOTES "the first build in about 4 minutes" (2026-12-03).
- [x] Compile every generated file with NDK clang for arm64: 107/107, 0 errors, 9 min wall on
      16 jobs, 262 MB of objects (2026-11-30). **M0 exit test passed.**
- [x] Instruction triage: the reachable `bsr` and `lock cmpxchg` cases are translated.
      The remaining flagged instructions are behind disabled SSE4.2 detection or were decoded
      from data. See [the instruction review](NOTES.md#2026-12-04-m6-hardening-pass-2-current-party-unimplemented-sites-frame-rate-controller-buttons).

## M1: headless boot ✅
Passed on the device rather than on a desktop host: the lifted exe boots on Android with all 332
imports bound and none unresolved, and reaches its main loop (M2, M3). The plan as written:
- Import surface (332): KERNEL32 29, MSVCR120 108, MSVCP120 61 (incl. data imports: vtables),
  SDL2 40, OPENGL32 53, glew 3, ftgl 25, ole32 3 (XAudio2 2.7 via CoCreateInstance), steam_api 10.
- `msvcp120.dll` and `ftgl.dll`: lift as second modules (`run_lift.py --prefix`) or reimplement;
  decide from their import surfaces.
- Risks measured: 47 `catch(...)` try blocks, 49 throw sites (42 rethrows), 3 `_setjmp3`
  (libpng), 3 threads, 15 `dynamic_cast`. First build: a throw stops with a report.

## M2: display ✅
- [x] SDL2 2.30.9 (zlib, `external/SDL2`) built into the APK; `GameActivity` is an `SDLActivity`,
      and `SDL_main` (in `libff6game.so`) boots the game on a 256 MB-stack thread.
- [x] gl4es (MIT, `external/gl4es`) static, `NO_LOADER`, hidden symbols: desktop GL 1.x on the
      GLES2 context SDL creates (`src/gfx/ff6_gl4es.c`).
- [x] Shims: SDL2's 40 imports with 32-bit handles and structures (`src/hle/ff6_sdl2.c`);
      OPENGL32 (FF6.exe 53 + ftgl.dll 34) and glew (`src/hle/ff6_opengl32.c`).
- [x] `ftgl.dll` (FTGL + FreeType) lifted as a third module: 2,608 functions, 5 files, 0 failures,
      from a copy rebased to 0x10100000 (`tools/ff6_rebase.py`; its own base is msvcp120.dll's).
- [x] The title screen renders on a dual-screen Android device.

## M3: playable ✅ (2026-11-30)

- [x] Readable title and dialogue text. pcrecomp patch 0028 fixes conditional branches
      after OR and XOR, including the FreeType branch that skipped all three character maps.
- [x] XAudio2 2.7 bridges the game's PCM mixer to AAudio. Device testing submitted non-silent
      PCM and the game survived an Android suspend and resume.
- [x] The Controls button toggles a touch controller. Device testing used its D-pad and
      A button to navigate the title menu and start a new game.
- [x] Android gamepad button events advanced Narshe dialogue and selected Continue.
- [x] Clear the first Narshe battle, quicksave, and restore the location and party after restarting.
      The test device wrote matching local and Steam Cloud stand-in save containers.
- [x] A new game on a physical controller, with sound and two mods on: the opening, the town
      battles, the mines gate and the guard, up to the Whelk fight. Saved to File 1 at the mines'
      save point, then after a full app restart the title offered Load Game and File 1 restored
      the place and party. No runtime stop in the run. M3 accepted as playable; Whelk itself was
      not beaten in testing.

## M4: Atma Weapon compatibility (in progress)
Atma Weapon's installer behavior comes from its MSI tables. The loader keeps mod files separate
from the player's original game assets.
- [x] `FFVI_Explore -moddingmode` exists because the game asks `main.obb` first and opens
      `obb/<name>` from disk only when `main.obb` has no such entry (0x0043F960 -> 0x00440120).
      Here a hook on that one lookup call (0x0043F9D3) answers "not in main.obb" when a mod, or the
      game folder itself, has `obb/<name>` (`src/host/ff6_mods.c`).
- [x] `.7z` mods: Atma Weapon extracts `Mods/*.7z` over the game root in name order, using the
      numbered names its installer stages them under (`assets/atma_mods.tsv`, 584 files).
      - Here each archive is extracted once into its own folder (`ModsPrep.java`, Commons
        Compress).
      - The folders are layered in the same order.
      - The game process indexes them, and the path layer opens a mod's copy (`ff6_paths.c`).
- [x] `.ips` patches to `obb/misc/rom.bin` (Nightmare Edition, difficulty, enemy offset, Celes):
      applied in the installer's order to the ROM read from the player's own `main.obb`
      (`ObbReader.java` / `tools/ff6_obb.py`), then recompressed to `obb/misc/rom.bin.gz` below
      every mod.
- [x] `.dif`/`.ips` patches to `ff6.exe`, applied to the mapped exe at start:
      - The data-only ones (Opera timing, 60 FPS chocobo/airship, Celes) need nothing more.
      - The code ones (Defilter, SANE UI, sprint shoes) run as lifted variants
        (`tools/ff6_atma_manifest.py` -> `run_lift.py --manifests`: 79 variants), chosen at run
        time by the bytes in memory, so switching one needs no rebuild.
      - A code change without a variant is reported.
- [x] Mods screen: installer option groups by category, with mutually exclusive variants and
      grouped files such as Celes Scene Restoration. Local archives and patches can be imported
      from Android's file picker.
- [x] On the test device: a title-screen mod and Defilter visible in game. The title shows TITLESCREEN_ADVANCE's
      "Advance Remastered" logo; with Defilter, field sprites have hard pixel edges where the
      unmodded game's are smoothed (2026-11-30).
- [x] Presets: the installer's "Remastered" and "Classic (SNES)" choices, plus "Customize mods"
      (the option groups one at a time) and, once mods are chosen, "Keep current choices".
      Selecting a preset queues its Android-compatible files and leaves the choices editable.
- [x] Music picker in place of FF6ModManager: 75 songs by title (its own names,
      `assets/atma_music.tsv`), each set to the game's track or one of the catalog's 378
      arrangements, kept in step with the file switches.
- [x] Downloads from Atma Weapon 2026's `URLs.ini`, which ships with the APK
      (`assets/atma/URLs.ini`, download links only; catalogs imported by earlier versions are
      removed).
      - Install uses cached files, downloads missing files, and prepares the selected archives
        and patches before Play.
      - Network or storage failures keep the selection and the files that completed.
      - "To download" lists what is still missing. "Downloaded Mods" shows what is on the device
        and deletes files.
- [x] Original and highlighted visual previews before applying a choice. The APK carries the
      2026.2.2 release's pictures (`assets/atma/previews.bin`, made by
      `tools/prepare_atma_previews.py`), so nothing has to be imported. The test device installed and
      launched Remastered (124 files), Classic (SNES) (100 files), and a custom setup with a title
      screen, a song arrangement, Defilter and Celes restoration.

### Second screen

The companion uses a non-focusable Presentation on the secondary display. The controller and
audio stay with the game.

- [x] The party from game memory, ten times a second: name, level, HP and MP bars, status (KO,
      Magitek, Poison, ...), all parties when the party is split; gil and steps
      (`src/host/ff6_companion.c`: the port keeps the SNES save RAM layout live; NOTES.md).
- [x] Companion layout:
      - a header with the place, play time, gil and the journal book;
      - the party column on the left (hidden with «);
      - six tabs (Overview, Party, Map, Items, Key items, Extras);
      - a deck: Menu, Save, Load, Battle speed, Battles, Auto.

      The physical controller stays with the game.
- [x] Overview follows the game:
      - In battle: the enemies with their HP, and a touch battle menu (commands, lists, targets,
        OK and Back) driven by presses on the game's first controller.
      - On the world map: the map.
      - In fields: items, used by the game's own item use without opening its menu.
- [x] Map name, live tile and heading, and a pannable and zoomable explored route. The journal
      lists locations visited during the current run.
- [x] Party member details with stats, equipment, and Esper. Items and Key items list the
      inventory.
- [x] Extras: battle speed, random battles, and the collections the game keeps (Espers, Bushido,
      Blitzes, Lores, Rages, Dances).
- [x] Deck: the game's menu, save states (Save only where the game would let you open its
      menu), the battle speed (1× to 4×), the random-battle rate, and Auto (the game's Auto
      Battle).
- [x] Launcher setting "Second-screen companion"; `FF6_COMPANION=0` turns it off.
- [ ] Full map floor plans. The current map shows the route already explored.
- [ ] Companion dimming during cutscenes.

## M5: build on Android ✅

- [x] The APK verifies a selected Steam folder and bundles a build kit with LLVM, Python,
      pcrecomp, and the FF6 host archives.
- [x] The launcher lifts `FF6.exe`, `msvcp120.dll`, and `ftgl.dll` from that folder and prepares
      lifted variants for installed executable code patches. The phone links and caches the
      ARM64 game library in its private storage.
- [x] The builder uses the catalog for all three pinned inputs and compiles each generated
      source as it becomes available.
- [x] APK inspection confirms it carries no precompiled game library or Steam game files.
- [x] Build from the Steam folder through Play on a dual-screen Android device, verify that work
      continues with both displays off, reach the title menu, and relaunch with the cached library.

## M6: polish (in progress)

- [x] Save states: the companion's Save and Load, and the launcher's Save States page.
- [x] Autosave every 1, 5 or 10 minutes of play and on backgrounding when saving is safe.
      If blocked by a battle or scene, a background save is deferred until play is safe again.
      Autosave writes its own file. Settings also offers Off.
- [x] Widescreen (16:9) on the field and the world map; battles and menus stay 3:2. Full-screen
      fades cover the sides too.
  - [x] Checked on the device (2026-12-04): the field in eight maps (the Narshe Mines, the
        opening's scenes, Narshe) fills the width with no seams; the HUD, hint and dialogue
        windows keep their 3:2 places.
  - [ ] Still to check on the device: the world map (the opening never shows it), a camera
        stopped at a map's left or right edge, sprites in the side areas.
- [x] Battle speed 1×, 2×, 3× or 4×: R3 in a battle steps through them, as does the companion's
      button at any time; Extras sets one directly. A corner notice on the game screen names
      the new speed (2026-12-03). The play clock runs at the same speed. Auto plays at 4×
      whatever is chosen.
- [x] Random battles: None, Half, Normal or Double (Settings > Random battles; the companion
      changes it for the session).
- [x] The camera starts on the party after the title's Continue.
- [x] Touch controls in the game's window style: one sliding D-pad, face buttons labelled
      with what they do, the small buttons beside the picture when there is room.
  - [x] Checked on the device (2026-12-04): at 3:2 the toggle, L, R, Select and
        Start sit in the bars; the D-pad and face buttons go over the picture's lower corners
        (the bars are too narrow for them). Touch OK and the D-pad drive the game.
- [x] Screens: a game with no input for 3 minutes lets the system turn them off. A Screen off
      build no longer wakes the screen or starts the game by itself.
  - [x] Checked on the device: a Screen off build finishing (2026-12-03).
- [x] Auto is the game's own Auto Battle. The companion deck's Auto (any time) and X in a battle
      switch it together. It stays on from battle to battle until turned off, and plays them
      at 4× (2026-12-03).
  - [x] The companion's Battle speed button shows 4× while Auto is on; a tap then sets the
        speed for after Auto ("3× once Auto is off") (2026-12-04).
- [x] Frame rate: the counter measures displayed frames. Prior field and battle checks held
      about 60 fps. Battle speed advances more game frames while showing roughly 60 per second.
- [x] Controller buttons (Settings): any game function on any button, two buttons swapping. Checked
      on the test device with A/B swapped and with Menu on X (2026-12-04).
- [x] Settings page in sections (Display, Controls, Gameplay, Sound, Second screen, Launcher), ◀ ▶
      to change a value. New: resolution, frame rate counter, screens-off time, touch control
      size/opacity/vibration, starting battle speed, autosave interval, game volume. Controller
      buttons has its own press-to-bind page. Checked on the test device (2026-12-04).
- [x] In-game settings: a swipe in from the side, or L3, pauses the game (picture and sound) under a
      panel. Touch controls, companion visibility and controller bindings apply live and persist.
      Leave game waits for the autosave, or offers Stay and Leave anyway if it cannot finish.
- [x] Game audio pauses when Android puts the device to sleep and resumes when the game wakes.
- [x] Startup autoload releases its input before stopping at its press or time limit.
- [x] The companion's field items act on the current party (`$1CF5`; it read 0 before). Checked
      with one party; a split party still needs a later save (2026-12-04).
- [x] No unimplemented instruction site is reachable: the SSE4.1 ones are behind the CRT's
      SSE4.2 check, the rest are data (2026-12-04).
- [ ] Validate all companion battle commands and enemy selection with a full four-member party.
- [ ] Validate companion Ether, revives, status cures and Tents. Potion and Hi-Potion were tested.
- [ ] Retest Android Back handling on Android 14 and later.
- [ ] Achievements stand-in.

## Hardening review

The milestone statuses above use the implementation and prior device runs in [NOTES.md](NOTES.md).
The current signed APK was inspected for ARM64 libraries, packaged mod catalogs and previews, the
checksum-verified build kit, and the absence of prebuilt game code and Steam game files.

- [x] Roll back the local Continue slot if replacing the cloud copy fails. Both synthetic tests
      and a forced write failure on Android preserved the original save. A successful retry
      loaded the kept state. [SaveStates.java](../android/app/src/main/java/com/ff6recomp/SaveStates.java)
- [x] The paused Random battles row displays the requested rate immediately. All four choices
      cycled without resuming gameplay. [GameActivity.java](../android/app/src/main/java/com/ff6recomp/GameActivity.java)
- [x] Reset frame timing after a pause or Android suspend. The first complete sample after
      waking the test device measured 59.8 FPS, with a 42 ms slowest active frame.
- [x] The in-game Companion screen label fits in the settings sheet. Off and On remove and
      restore the live secondary presentation.

## Feature priorities

| Priority | Feature | Status | Remaining work |
|---|---|---|---|
| S | Native ARM64 execution | Implemented | Existing APK and build kit checked. Prior on-device builds reached gameplay. |
| S | Atma Weapon Overhaul compatibility | Partial | Android presets, music, overlays and supported patches work. Windows utilities and ReShade are outside the Android loader. |
| S | Integrated mod loader | Implemented | Catalog downloads, previews, ordering, local archive and patch import, and cached extraction. Arbitrary executable changes require a supported lift. |
| S | Original and enhanced graphics modes | Implemented through mods | Play with stock graphics or select enhanced presets and individual options before launch. |
| S | Smooth 60/120 FPS rendering | Partial | About 60 displayed fps in tested scenes. The game's surface requests 60 Hz. Native 120 FPS gameplay has no mode. |
| S | Widescreen | Partial | True 16:9 in tested field maps. World map, map edges and side-area sprites still need verification. Menus and battles use 3:2. |
| S | Dual-screen support | Implemented | Live companion, controls and in-game toggle. Floor plans, dimming and broader gameplay coverage are still open. |
| A | Original and remastered soundtracks | Implemented | The catalog has 75 song selectors and 378 arrangement archives. Stock tracks are selectable. |
| A | Custom font and sprite packs | Implemented | Catalog font and sprite choices, plus local mod archives that use the game's asset paths. |
| A | 2×/3×/4× battle speed | Implemented | R3 by default, remappable. Gameplay returns to 1× outside battle. |
| A | Auto-battle | Implemented | Companion Auto and the game's Auto Battle share a switch and stay on across wins. |
| A | Encounter frequency settings | Implemented | None, Half, Normal and Double work through the launcher, companion and paused settings. |
| A | Save importing | Partial | Reads compatible Steam saves copied into the game's save folder. A dedicated import and format-conversion workflow is missing. |
| A | Autosave | Implemented | Interval and background saves, safe-scene checks and explicit handling of Leave failures. |
| A | Bestiary | Missing | The companion shows enemies in the current battle. There is no AtmaRecomp bestiary or encounter history. |
| B | Achievement system | Missing | The Steam shim reports achievement stats unavailable. |
| B | Built-in randomizer | Missing | No built-in randomization workflow. |
| B | New Game Plus | Missing | No carry-over mode. |
| B | CRT filters | Missing | No CRT or scanline controls in the renderer. |
