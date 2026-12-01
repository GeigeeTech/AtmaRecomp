# FF6Recomp roadmap

Goal: FINAL FANTASY VI (Steam, 2015 PC release, app 382900) statically recompiled from its 32-bit
x86 `FF6.exe` to native ARM64 Android, shipped as one APK whose entry point is an Atma Weapon-style
mod launcher. Route: FF7Recomp's (pcrecomp `lift32` + win32hle, flat guest memory, on-device build).

Pinned input: `FF6.exe` SHA-1 `235bc6bfaa4950c3fb2e8c1ab70509fd6258e359` (built 2015-12-21, VS2013).

## Rules
- Nothing derived from the game goes in the repo or the APK: the player's device lifts and builds
  its own `FF6.exe`. Only `config/catalog.json.gz` (function addresses) is committed.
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
| M0 | Lift | `FF6.exe` catalogued and lifted; every generated file compiles for `aarch64-linux-android` with no errors; lift statistics recorded below |
| M1 | Headless boot | The lifted exe, mapped at 0x400000, runs on the host from the CRT entry through `WinMain`, opens `main.obb` with its own reader and reaches the main loop; no unimplemented import |
| M2 | Display | GL 1.x on GLES 3, the SDL2 shim (32-bit structures), `ftgl.dll`; the title screen renders on an Android device or emulator |
| M3 ✅ | Playable | Input (controller + touch), XAudio2 on AAudio, saves; new game through the Narshe mission with sound |
| M4 | Mods | Atma Weapon compatibility: the `obb/` overlay, `.7z` mods, `.ips`/`.dif` patches to `ff6.exe` and `rom.bin`; mods applied and visible in game; presets and the music picker; the second-screen companion |
| M5 | Launcher APK | Import the Steam folder, on-device lift + build, the mod platform (catalog from `URLs.ini`, presets, music picker), downloads |
| M6 | Polish | Save states, frame rate, controller mapping, achievements stand-in |

## M0: lift
- [x] Toolkit: pcrecomp @ 35548b8 + FF7Recomp's 21 patches (`tools/setup.ps1`).
- [x] Seeds from base relocations stored in data sections (`tools/ff6_seeds.py`).
- [x] `run_lift.py catalog` -> 19,189 functions (17 min, ~10 GB RAM); `config/catalog.json.gz` (addresses only).
- [x] `run_lift.py lift` -> `gen/`: first lift 579 files / 48.2M lines, ~75% duplicates of one
      interpreter function; with case-label exclusions and shared regions: 103 files, 7.15M lines,
      364 MB, 0 failures (78 s).
- [ ] Fold the remaining 34 large bodies into regions (group by covered range, merged block partition).
- [x] Compile every generated file with NDK clang for arm64: 107/107, 0 errors, 9 min wall on
      16 jobs, 262 MB of objects (2026-11-30). **M0 exit test passed.**
- [ ] Triage the real unimplemented instructions (`bsr`, `pmulld`, `fisttp`, `lock`) as pcrecomp patches.

## M1: headless boot (plan)
- Import surface (332): KERNEL32 29, MSVCR120 108, MSVCP120 61 (incl. data imports: vtables),
  SDL2 40, OPENGL32 53, glew 3, ftgl 25, ole32 3 (XAudio2 2.7 via CoCreateInstance), steam_api 10.
- `msvcp120.dll` and `ftgl.dll`: lift as second modules (`run_lift.py --prefix`) or reimplement;
  decide from their import surfaces.
- Risks measured: 47 `catch(...)` try blocks, 49 throw sites (42 rethrows), 3 `_setjmp3`
  (libpng), 3 threads, 15 `dynamic_cast`. First build: a throw stops with a report.

## M2: display (in progress)
- [x] SDL2 2.30.9 (zlib, `external/SDL2`) built into the APK; `GameActivity` is an `SDLActivity`,
      and `SDL_main` (in `libff6game.so`) boots the game on a 256 MB-stack thread.
- [x] gl4es (MIT, `external/gl4es`) static, `NO_LOADER`, hidden symbols: desktop GL 1.x on the
      GLES2 context SDL creates (`src/gfx/ff6_gl4es.c`).
- [x] Shims: SDL2's 40 imports with 32-bit handles and structures (`src/hle/ff6_sdl2.c`);
      OPENGL32 (FF6.exe 53 + ftgl.dll 34) and glew (`src/hle/ff6_opengl32.c`).
- [x] `ftgl.dll` (FTGL + FreeType) lifted as a third module: 2,608 functions, 5 files, 0 failures,
      from a copy rebased to 0x10100000 (`tools/ff6_rebase.py`; its own base is msvcp120.dll's).
- [x] The title screen renders on the AYN Thor.

## M3: playable ✅ (2026-11-30)

- [x] Readable title and dialogue text. pcrecomp patch 0028 fixes conditional branches
      after OR and XOR, including the FreeType branch that skipped all three character maps.
- [x] XAudio2 2.7 bridges the game's PCM mixer to AAudio. The Thor test submitted non-silent
      PCM and the game survived an Android suspend and resume.
- [x] The Controls button toggles a touch controller. The Thor test used its D-pad and
      A button to navigate the title menu and start a new game.
- [x] Android gamepad button events advanced Narshe dialogue and selected Continue.
- [x] Clear the first Narshe battle, quicksave, and restore the location and party after restarting.
      The Thor wrote matching local and Steam Cloud stand-in save containers.
- [x] A new game on the Thor's own controller, with sound and two mods on: the opening, the town
      battles, the mines gate and the guard, up to the Whelk fight. Saved to File 1 at the mines'
      save point, then after a full app restart the title offered Load Game and File 1 restored
      the place and party. No runtime stop in the run. M3 accepted as playable; Whelk itself was
      not beaten in testing.

## M4: Atma Weapon compatibility (in progress)
How Atma Weapon applies mods, from its MSI (NOTES.md), and what does it here. The player's game
folder is never changed:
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
- [x] Mods screen: a switch per local file, following the installer's options (one choice per
      option variable; files of one option value go together).
- [x] On the Thor: a title-screen mod and Defilter visible in game. The title shows TITLESCREEN_ADVANCE's
      "Advance Remastered" logo; with Defilter, field sprites have hard pixel edges where the
      unmodded game's are smoothed (2026-11-30).
- [x] Presets: the installer's "Remastered" and "Classic (SNES)" buttons (its Presets dialog: 46 and
      23 option values plus a choice for each of 75 songs) and "Create your own" (start empty).
      A preset switches on its files that are on the device and reports the rest
      (`assets/atma_presets.tsv`, `AtmaPresets.java`). Remastered: 121 files.
- [x] Music picker in place of FF6ModManager: 75 songs by title (its own names,
      `assets/atma_music.tsv`), each set to the game's track or one of the catalog's 378
      arrangements, kept in step with the file switches.
- [ ] Downloads, so presets and the music picker have their files (M5).

### Second screen (AYN Thor)
The design follows FF7/8/9Recomp (bhuiyah): a `Presentation` on the presentation display that is
not the game's (the Thor's 1240x1080 bottom screen), not focusable, so the pad and the game's
volume stay with the game (`Companion.java`, `CompanionView.java`).
- [x] The party from game memory, ten times a second: name, level, HP and MP bars, status (KO,
      Magitek, Poison, ...), all parties when the party is split; gil and steps
      (`src/host/ff6_companion.c`: the port keeps the SNES save RAM layout live; NOTES.md).
- [x] A deck of pad buttons (Menu, Hint, Start, L, R, Cancel, Confirm) through the touch
      controller's virtual pad, and the touch controller's switch (which leaves the game
      screen while the second screen shows). Verified on the Thor: a battle won with the deck's
      Confirm, Menu opens the menu, the pad keeps focus.
- [x] Launcher setting "Second screen"; `FF6_COMPANION=0` turns it off.
- [ ] Location name: the exe's per-map name table (multi-language entries) needs the lookup
      from the map number (`$1F64`).
- [ ] Play time (not in the live block: `$1863` is only written at a save), inventory, espers,
      the battle view (enemies), and dimming during cutscenes.
