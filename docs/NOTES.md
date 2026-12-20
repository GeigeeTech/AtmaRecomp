# AtmaRecomp engineering notes

A dated log of findings. Newest last.

## 2026-11-30: input analysis and M0 setup

**The game.** `FF6.exe` (Steam app 382900, the 2015 port of the 2014 mobile version): 32-bit x86
PE, VS2013 (linker 12.0), image 0x400000-0x01E14000, `.text` 7.3 MiB, base relocations kept
(14,272 code pointers), 493 RTTI classes, SSE2 floating point, no DRM. 332 imports.

**main.obb.** 739 MB "XBB\x01" container: 4,896 entries indexed by name hash, each XOR-obfuscated
with one keystream from byte 0 (the decoder is in the exe). Contents: 2,532 gzip, 1,603 PNG,
369 "AKB " audio, 334 PVR textures. The exe has a loose-file path: the string `obb/%s` sits next
to `.gz` and `main.obb` in its loader; the install already ships `obb/font/*.ttf` and
`obb/window_st*.png` loose. The embedded GBA ROM is `obb/misc/rom.bin` (stored `.gz`).

**Atma Weapon (2026 2 2).** Read statically, never run (treated as untrusted). An Advanced
Installer setup (Caphyon components validly signed; the author's bootstrapper and FF6ModManager
unsigned) with a 44 MB MSI. Its mod logic, from the MSI tables:
- 595 downloads (`URLs.ini`, all Dropbox, no size or MD5 checks) into `Mods/`, `Patches/`, `Tools/`.
- `.7z` mods extracted into the FF6 root with 7za.
- `dif_patcher.py` / `ips.py` (run on a downloaded WinPython) patch `ff6.exe`,
  `FF6_Launcher.exe` and `obb\misc\rom.bin` (after `rom.bin.gz` is unpacked).
- `FFVI_Explore.exe -mainobbpath=... -moddingmode -quit`.
- PowerShell backup/restore of the game folder; FF6ModManager (.NET 8 WPF) picks music tracks
  (`BGM_Sxxx` properties -> `bgm_selections.ini`).

**A0: the APK shell runs.** `android/` (Gradle 8.14.3 wrapper, AGP 8.13.2, NDK 28.2, plain Java
with no AndroidX, arm64-v8a only) builds in ~20 s. On an x86_64 emulator with ARM translation:
- `FF6.exe` verified by SHA-1; `main.obb` and `obb/` found (pushed with adb to
  `Android/data/com.ff6recomp/files/game`, the developer path; the launcher also takes a folder
  picked with the system file picker).
- Atma Weapon's `URLs.ini`: 22 categories, 584 files (the first section, `[Patches]`, follows a BOM).
- Guest memory probe (`MAP_FIXED_NOREPLACE`): FF6's image range 0x00400000-0x01E14000 is free in
  the app process. The preferred heap address 0x33000000 was taken (EEXIST). The allocator can find
  a free range using /proc/self/maps.

**A0 on native Android.** The APK ran directly on ARM64. The guest image and preferred
heap range were available in the app process. The heap allocator still checks for conflicts
at startup.

**M0 catalog and lift.**
- Catalog (`run_lift.py catalog`, 1,027 s, peak ~10 GB RAM):
  - 14,966 initial candidates (12,153 call targets, 5,634 prologues, our seeds), then 6 discovery
    rounds. The data scan alone found 2,904 functions reachable only through pointers.
  - Result: 19,189 functions. Saved as `config/catalog.json.gz` (5.6 MB, addresses only), so a
    device never repeats discovery.
- Lift (482 s): 19,189 functions -> 579 files, 48.2M lines, 2.48 GB of C, 0 lift failures.
  The original output included large functions and per-lane SSE2 code.
  10,468 indirect-call and 4,212 indirect-tail sites.
- Unimplemented instruction sites (148):
  - Mostly opcodes VS2013 never emits (`salc` 46, `ljmp` 14, `int` 12, `aam`/`aaa`/`daa`/`aas`,
    `iretd`, `lcall`, `into`, `hlt`, `cli`/`sti`, `bound`, `ins*`), i.e. data decoded as code.
  - Real ones to patch into lift32: `bsr` 1, `pmulld` 2 (SSE4.1, likely a CPU-dispatched path),
    `fisttp` 2, `lock` 2, `repz` 1.
- Compile sample: 6 files of 2.9 MB each compile for aarch64-linux-android29 at -O1 in ~7 s each.

**The first lift was ~75% duplicates.**
- What: 337 of the 579 files held ONE function each: the same 5.42 MB, 98,670-line body.
- Why: an interpreter-style function at 0x005DC9C6-0x00612F43 (217 KB, 1,151 blocks; most likely
  the event/script engine) has hundreds of catalog entries of kind "alias".
  - Most are switch case labels whose jump tables sit in .text right after the function
    (0x00612F48...).
  - About 64 more are addresses loaded by `push offset label` style instructions, i.e. real runtime
    targets.
  - lift32 lifts each entry as everything reachable from it, so each entry was a full copy, and
    each copy took ~6 min to compile at -O1. The full compile check would have taken ~2 h.
- Fixed in the toolkit:
  - `tools/ff6_exclusions.py` -> `config/exclude.txt`: 6,417 aliases that are blocks of another
    function and are not called, not stored in data, not referenced by an instruction, and not
    jumped to from another function. Each becomes a stub that stops with its VA if ever reached.
    The containing function's own C switch covers them (370 case labels in the big one).
  - `run_lift.py` shared regions: entries with identical block sets lift once as
    `region_<va>(entry)` (a switch on the entry VA to the block label) plus one-line `sub_<va>`
    wrappers; `gen_extents.py` gives every wrapper its region's ranges. 22 regions, 202 entries,
    all labelled.
- Re-lift: 78 s, 103 files, 7.15M lines, 364 MB (from 48.2M lines / 2.48 GB), 0 failures,
  104 unimplemented sites besides the exclusion stubs.
- **M0 exit test passed:** all 107 generated files compile for aarch64-linux-android29
  (NDK 28.2 clang 19, -O1, the Android build flags, `portable_guest.h` force-included) with 0 errors:
  553 s wall on 16 jobs, 262 MB of objects. The slowest files (~5.8 min each, e.g.
  recomp_0029/0032/0039) are the remaining large bodies.
- Still to do: 34 large bodies are still lifted separately because their entries split a block at
  their own address (block lists differ by one split). Grouping by covered address range, with a
  merged block partition, would fold most of them into the existing regions. (Done 2026-12-03:
  see "the first build in about 4 minutes".)

**M1: first boot on the test device.**
- APK structure: launcher (main process, libff6recomp.so) plus GameActivity in its own `:game`
  process.
  - libff6game.so = the lift + pcrecomp win32hle + `src/host` + `src/hle`.
  - The log goes to `Android/data/com.ff6recomp/files/logs/game.log`.
  - Fatal signals and runtime stops end only the game process, with an exit code.
- Game files: the launcher prefers the app's own folder (`Android/data/com.ff6recomp/files/game`,
  no permission needed). A folder elsewhere (Games/FF6) needs "All files access", which the user
  grants from the Play button; granting it over adb was refused by the tool policy.
- pcrecomp patches added:
  - 0022: mach_release_all/mach_reacquire for blocking shims, and hle_set_last_error.
  - 0023: win32hle defines and saves the SSE register file (g_xmm, g_mxcsr). Without it the link
    failed, and xmm state would have leaked between guest threads.
  - 0024: lift32 cmpxchg r/m32 and bsr/bsf.
- First run: FF6.exe mapped at 0x00400000; 332 imports bound, 0 unresolved; 10 data imports
  given memory (vtables, _fmode, _commode, _acmdln, ...).
  - The CRT entry ran __security_init_cookie (QueryPerformanceCounter, GetCurrentProcessId,
    GetCurrentThreadId, GetSystemTimeAsFileTime) and __crtGetShowWindowMode.
  - Then it stopped at `lock cmpxchg [esi], ecx` (0x00B3CCBE, __native_startup_lock): lift32 had
    no cmpxchg. Fixed by 0024.
- run_lift.py now removes stale files at the end instead of all files first, so a re-lift
  recompiles only what changed.

**M1: boot to SDL_Init, with msvcp120.dll lifted as a second module.**
- Stops met and fixed, in order:
  - `_Mtx_init` (std::mutex in a static constructor): `src/hle/ff6_msvcp120.c` (mutexes and
    condition variables as host objects; the throw helpers stop with their message).
  - A garbled stub name: hle_resolve_or_stub keeps the name pointer, so dynamic names are
    strdup'ed.
  - ISteamUser[1] BLoggedOn, [2] GetSteamID, [6] GetUserDataFolder: `src/hle/ff6_steam.c`.
    Saves and settings now live in `<game>/userdata`. `src/host/ff6_paths.c` translates
    Windows paths (backslashes, drive letters, case-insensitive lookup).
  - `basic_istream` constructor: FF6.exe's inline iostream code reads the library objects'
    fields, so msvcp120.dll from the game folder is lifted rather than reimplemented.
- msvcp120.dll (base 0x10000000, 0x71000 bytes):
  - Its read-only data is merged into .text, so vtables and the CRT initializer tables live
    there and decode as bogus code. `ff6_seeds.py --all-pointers` seeds every relocated pointer;
    the case labels among them are excluded.
  - 5,332 functions, 981 excluded, 18 files.
  - pcrecomp 0025 adds a second dispatch table; 0026 adds `xadd` (25 `lock xadd` reference
    counts); 0027 treats `rep ret` as `ret`.
  - `src/host/ff6_modules.c` maps it, binds its 205 imports, links 47 of FF6.exe's imports to its
    real exports (functions and data), keeps 14 as FF6 shims (mutexes and condition variables:
    the DLL builds them on ConcRT; the throw helpers), and runs DllMain.
  - `src/hle/ff6_msvcr120_ext.c` supplies its start-up: CRT heap, FLS, critical sections, the
    "C" locale, strings, ctype, _fsopen, std::exception, math.
- Result: DllMain returns 1. FF6.exe runs its CRT start-up, static constructors, SDL's WinMain and
  its main (single-instance event, Steam init, user data folder, settings through iostreams), and
  stops at `SDL_Init` (0x005CB8C0): the M2 boundary.

**M2: display. The title screen renders on the test device.**
- Window, context, input: SDL2 2.30.9 built from `external/SDL2`. `GameActivity` is an
  `SDLActivity`, and SDL's thread calls `SDL_main` in `libff6game.so` (argv: game folder, log).
  The game's 40 SDL 2.0.4 imports are shims on it (`src/hle/ff6_sdl2.c`):
  - handles map to small guest values;
  - SDL_Event is copied as is (same 56-byte layout); the pointer-carrying events are dropped;
  - the window is forced fullscreen, since otherwise Android's system bar takes 55 px (1920x1025).
- OpenGL: gl4es (MIT) built static with `NO_LOADER`, hidden symbols, `--exclude-libs`. Its
  `gl*` names stay inside the library and it reaches GLES2 only through our lookup (libGLESv2,
  then eglGetProcAddress): `src/gfx/ff6_gl4es.c`. The OPENGL32 shims (FF6.exe 53, ftgl.dll 34,
  glew's 2 function-pointer variables) call it (`src/hle/ff6_opengl32.c`). It reports
  "2.1 gl4es wrapper 1.1.7".
- ftgl.dll (FTGL + FreeType, the text renderer) lifted as a third module: 2,608 functions,
  5 files, 862 case labels excluded, 0 failures.
  - It also wants base 0x10000000 (msvcp120.dll's). It is lifted from a copy rebased to
    0x10100000 (`tools/ff6_rebase.py`, 4,485 relocations), and `ff6_modules.c` maps the user's
    file there with the same relocations.
  - Its extra CRT needs: `_setjmp3` (FreeType's validator), `_CIatan2`, `_libm_sse2_*`,
    `operator new[]`, `__RTDynamicCast`.
- Stops met and fixed, in order:
  - `CoInitializeEx`: ole32 (`src/hle/ff6_ole32.c`). CoCreateInstance(XAudio2) answers "class
    not registered" until M3, and the game's own no-sound path runs.
  - `ISteamRemoteStorage[10]` (FileExists, interface 012): Steam Cloud is a folder,
    `userdata/cloud`. The game keeps `userdata/data` (its 147,280-byte save file, header
    "FINAL FANTASY VI mobile") and `cloud/data` identical. Which call writes the cloud copy is
    not in the log yet; to look at with saves in M3.
  - `__RTtypeid`, then `__RTDynamicCast`: walk MSVC's RTTI records in guest memory.
  - `_libm_sse2_tan_precise` and the rest of the family (sin, cos, acos, pow).
  - SIGSEGV in ftgl's `memset` thunk: `new[]` returned NULL for a glyph atlas (10,943 glyphs,
    32 px cells). The guest heap was 256 MB; FF6.exe is not large-address-aware, so on Windows
    it had 2 GB. The heap is now 1.25 GB at 0x20000000 (MAP_NORESERVE). A failed `new` now
    stops with "out of guest memory", since MSVC's throws.
  - After ~35 s of the title sequence: an ICALL to unlifted 0x0041D780. The function sits right
    after a switch jump table, and a bogus decode of the table bytes ran a 5-byte instruction
    over its entry, so discovery dropped it although it was seeded. 5 seeds were lost that way
    (0x41D780, 0x47BC20, 0x4AE110, 0x5A55C0, 0x5B06A0).
    - `run_lift.py catalog-seeds` adds them to an existing catalog in seconds;
      `catalog --recover-seeds` does it during discovery.
    - This is not safe for `--all-pointers` seeds: msvcp120.dll's 616 "dropped" seeds are
      vtables and data.
    - Catalog: 19,194 functions.
- The crash report now includes the top 24 dwords of the guest stack.

**M0 setup.** pcrecomp @ 35548b8 + the initial 21 upstream patches apply cleanly. Seeds: 2,785 code
addresses referenced from data sections, plus the entry point (pointers stored in `.text`, 7,169,
are jump tables and `push offset` and are not seeded).

## 2026-11-30 M3 on the test device

- The title and dialogue rendered empty squares because the lift paired an OR with an unsigned
  comparison of the result against itself. Patch 0028 uses x86 logical flags for OR and XOR.
  FreeType then registered all three character maps in the shipped font and selected Unicode.
- FF6's software mixer submits PCM16 buffers through XAudio2 2.7. The Android shim queues them
  to AAudio and calls back into the guest to request refills. the game produced stereo at
  32 kHz and restored audio after Android suspend and resume. `FF6_XAUDIO2=0` disables the shim.
- The Controls button toggles a touch controller backed by SDL. Android starts with the deck
  visible when it detects no gamepad. `FF6_TOUCH_CONTROLS=0` or `1` overrides that default.
  FF6 indexes opened controllers densely, so the name lookup skips unmapped SDL joysticks.
- FF6 checks whether Steam's achievement interface is available. The runtime reports it
  unavailable offline, which avoids an achievement call stopping the game during the intro.
  Save and settings comparisons use the open file's timestamps. The local cloud stand-in
  writes a temporary file and replaces the prior save after the full write succeeds.
- An isolated installation cleared the first Narshe battle. Quicksave wrote matching local
  and cloud containers. Continue after an APK update restored the same field and party stats.

**M3 run in the regular app (TITLESCREEN_ADVANCE + Defilter on).**
- A physical controller drove the game, including held buttons and the D-pad.
- FF6's pad layout: A confirms, B cancels, Y opens the main menu, X toggles the hint banner
  ("Head into the depths of Narshe, kupo.").
- New game -> opening -> credits march (not skippable) -> Narshe -> guard battles -> mines.
  The gate in the mines opens when Terra stands in front of it (Biggs and Wedge blast it).
  The sparkle west of the mine entrance is the save-point tutorial, and Save works there.
- Saved to File 1, force-stopped the app, Play: the title gains "Load Game" once a numbered
  file exists ("Continue" is the quicksave), and File 1 restored the mines, party and time.
- Android reported the game's AAudio stream as started (USAGE_GAME) the whole run, and the log
  has one "non-silent PCM" line and no audio errors.
- The game writes the cloud container at each save and when returning to the title.
- The cloud copy came out mode 0600 (mkstemp's), unlike every other file; the stand-in now gives
  the temporary file the save's own permissions (or fopen's: 0666 less the umask) first.

## 2026-11-30 M4: game state in memory, the second screen, presets and music

**The port keeps FF6's SNES save RAM, live.** A save slot in `userdata/data` (147,280 bytes,
"FINAL FANTASY VI mobile") is unencrypted, and from offset 0x80 it is SNES RAM from `$1600` on:
- `$1600 + 37*i`: character i in the SNES layout (actor, graphic, an unused 6-byte name, level,
  HP, max HP, MP, max MP, experience, status bytes, commands, stats, esper, equipment).
  Records 14 and 15 were Wedge and Biggs (actors 0x20, 0x21).
- `$1850 + i`: party bits (0-2 party, 3-4 battle slot, 5 row); `$1860` gil; `$1863` play time
  (h, m, s; written at a save, not live); `$1866` steps; `$1F64` map number (0x29 in the mines).
- Not SNES-shaped: `$1869` (inventory in the SNES game) and `$1A6D`.
- Names are UTF-8, 27 bytes each, in a separate table (save offset 0x1284). An unnamed Terra
  is "??????", as in the game.
In memory (pinned FF6.exe), found with the new `FF6_MEMFIND` probe (`src/host/ff6_debug.c`:
byte patterns with wildcards, and `dump <addr> <len>`):
- the live block is in FF6.exe's data section at a fixed address: `$1600` = 0x0145ADBC. A second
  copy at 0x01432518 is the loaded slot and does not change; heap copies are save buffers.
- the live name table is at 0x01438550.
- the exe holds location names as multi-language entries ("Narshe Mines\0", 0xC8 0xB5, then the
  other languages) around 0x011927CE, one per map, with no pointer table: the map -> name lookup
  is still to be found.

**Second screen.** `Companion` puts a `Presentation` on the first presentation display that is not
the game's. It is not focusable, and any key event it gets goes to the game's activity: after
touches on the bottom screen, focus stayed on GameActivity. It is up from onStart to onStop.
`ff6_companion.c` builds the JSON snapshot every 6th presented frame on the game thread; JNI hands
it to Java as bytes, because names are game memory and `NewStringUTF` aborts on invalid UTF-8 in
debuggable builds. The deck's buttons share the touch controller's SDL virtual pad: one mask from
both, and the pad stays attached while the second screen is up.

**Presets and music** come from the MSI:
- the Presets dialog's ControlEvent rows: each button sets option properties, plus
  `BGM_SELECTION`;
- the music files: `BGM_SELECTION` names an `AI_TempFile` stream holding a bgm_selections.ini.
  Remastered mixes SKLC, Grassus PR and KVG; Classic is all Grassus TSSF-SO; "Create Your Own"
  is all default;
- song titles are FF6ModManager's strings (s099 has none).

**A selection file the app could not write.** `atma/selection.txt` had been pushed with adb in an
earlier test, so it was owned by `shell` with mode 644. The Mods screen's changes were dropped
silently. `saveSelection` now replaces a file it cannot write and reports a failure.

## 2026-11-30 (evening) M4, Codex: the Atma launcher, previews, companion tabs, setup flow

Commit `7d581f4`. This entry was written afterwards from Codex's session log and the code.

**Atma Weapon on Android.**
- Downloads (`AtmaDownloads`):
  - URLs are taken from the imported `URLs.ini`. Dropbox links are rewritten to `dl=1`, because
    the shared-link page is HTML.
  - Each file is saved to a temporary file, checked (`validate`: archive or patch format, `.dif`
    lines) and then moved into place.
  - Finished files are reused. A cancel or failure keeps the files that completed.
- Catalog import (`AtmaCatalog.install`): a standalone `URLs.ini` or `URL.ini`, or the Atma
  release ZIP, which carries both the catalog and the installer.
- Filename fixes: some installer names differ from the catalog's. `UI_Blitz_Sabin's_Chi-Alternate.7z`
  was added; `Font_Text_Bamethyst38_BookAntiqua.7z` was dropped in favour of `FONT_BOOKANT.7z`.
  The presets gained `colicons`, `atmatransparency` and `wallp`.
- Options (`assets/atma_options.tsv`): the installer's option groups, from its MSI control tables,
  as section, option, title, value and label. `AtmaOrder` groups `mobs_altkefka_*` as
  `kefka_battle` and `difficultymod`/`nightmare_edition` as `difficulty`. Files may now carry
  several values (`-or` conditions).
- Android-supported files (`ModsPrep.supported`): `.7z`, `.zip`, `.ips` and `.dif`. ReShade,
  ips_py, the RetroArch shaders, FFVI_Explore, the tile tool and the Windows utilities are left out.
- Previews (`AtmaPreviews`, `assets/atma_previews.tsv`): an index of the 2026.2.2 installer's image
  streams, with names, sizes and byte ranges in the MSI. Two sources are recognised by SHA-256:
  `Atma Weapon.exe`, where the ranges count from a base of 9,683,252, and its bare MSI, base 0.
  Importing the release ZIP, which holds the installer and the catalog, sets up both. The
  pictures are read from the player's own file. `ModChoiceDialog` shows the original beside the highlighted
  choice, and **Use selection** applies it. `PresetPicker` does the same for presets.
- First run (`MainActivity`): game folder, then the catalog (or **Continue without a catalog**),
  then the preset with its preview, then customize or **Skip customization**, then Play. The
  first page has no Back button; the last has Play instead of Next. **Run setup again** reopens
  it.
- Checked in an isolated installation:
  - Remastered (124 files) and Classic (SNES) (100 files) were installed and the game launched
    with them;
  - a custom set (title screen, one song, Defilter, Celes restoration) was confirmed in the game
    log;
  - the ZIP import and cancel-then-resume were checked;
  - the first-run flow was checked through Android's folder picker.

**Companion layout.** One view sat above four bottom tabs: Map, Party, Item and Journal. The
touch controls toggle returned to the game screen.

Codex's memory findings (`src/host/ff6_companion.c`, snapshot v2):
- the map number is `$82`, used by the field loader at 0x00821030 (`$1F64` is the saved copy);
- `$0803` selects the player in the field object table at `$0867`, objects being 0x29 bytes
  apart; the tile x/y are at +0x13/+0x14 and the facing at +0x18;
- the inventory is 288 slots (`ITEM_SLOTS` 0x120): IDs at 0x014927CC and quantities at
  0x014928EC, read through the accessor at 0x004E4180. A quantity's high bit adds 256 to the
  item ID;
- names come from the player's `FF6.exe` (`CompanionData`): items and Espers at file offset
  0xC9D3C1 (Espers from text index 336), locations at 0xD8F8B2. Each entry holds 13 languages
  separated by `00 C8 B5`, English first. Locations are indexed by the `$82` map number; 0 and 1
  are the two world maps;
- the map draws the route walked this session (pan, pinch, Recenter), and the Journal lists the
  places visited this session.

**Left unfinished.** The progress-bar request (one bar for downloading, extracting and finishing;
process n of m, the percentage, mod n of m) stopped during the implementation, just after
its first patch:
- that patch added `ModInstall.java` (the phases and weights, and a `Tracker` implementing
  `ModsPrep.Progress`);
- it changed `AtmaDownloads` to `pending` + `download` + `transfer` progress.

The commit therefore does not compile (6 errors):
- `ModsPrep.Progress` has no `transfer(String, long, long)` or `transferLabel(...)`;
- `MainActivity:453` and `ModsActivity:331` still call the removed `AtmaDownloads.install(...)`;
- nothing calls `ModInstall.run` yet.

## 2026-12-01 M4: one progress bar for mods; the companion layout

**Progress bar (commit `a3d7971`).** `ModInstall.run` drives the whole install as one timeline:
- the processes are Downloading mods, Extracting mods and Finishing touches. A process with
  nothing to do is left out of the count;
- archives count by size, and extraction reports bytes;
- `InstallProgressView` shows `Process n of m: name | bar % | Mod n / total` in both the setup
  flow and Manage mods.

Tested on the test device by moving two archives aside, which forced a fresh download and extraction.

**More of the SNES RAM, live** (probed with `FF6_MEMFIND` on File 1, Narshe Mines):
- `$021B-$021D`: play time (h, m, s), ticking. `$1863` is only a save's copy.
- **Battle RAM sits at the SNES addresses too**, and is filled with 0xFF outside battle.
  - `$3A76`: party members fighting (255 in the field).
  - Entities 0-3 are the party by battle slot; 4-9 are the monsters.
  - Per entity: `$33A8` monster ID, `$3BF4` HP, `$3C08` MP, `$3C1C` max HP, `$3C30` max MP.
  - Three Wererats (ID 19) at 24 HP.
- `$1F6E`: the random-encounter counter. Steps add to it; a battle resets it to 0.
- Collections: espers `$1A69`, Bushido `$1CF7`, Blitzes `$1D28`, Lores `$1D29` (3 at the
  start), Rages `$1D2C`, Dances `$1D4C`.
- Key items: bits at `$1EBA`, read in the game's name order (19 names). Not yet checked
  against a save that has any.

**Names and portraits from the player's FF6.exe and main.obb.** These are English records of the
13-language tables.
- Monsters: file 0xCC29F3, by ID.
- Key items: file 0xD38E7A. Each entry has a `00 C8 AE` marker in front.
- Portraits: `Graphic/Ui/Face_M/F_<graphic>000_M.png`, where the graphic is byte 1 of the
  character record (Wedge and Biggs: 0x0E, the soldier). The panel takes a selected mod's copy
  first (profile overlays), then main.obb's.

**The frame limiter.** `0x0045FEF0` waits out `table[mode]` from the doubles at 0x0121ECF0
(1/120, 1/60, 1/30, 1/20, 1/15, 1/5).
- `0x0045FEB0(mode, flag)` sets the mode: 1 is normal, and some scenes use 2-4.
- Atma's FPS60CHOCOBOAIRSHIP.dif turns entry 2 (1/30) into 1/60.
- The panel's Speed divides the whole table (2x/3x) and swaps without vsync while above 1x
  (`ff6_sdl_vsync`).

**Companion rework** (`CompanionView`, `CompanionArt`, snapshot v3). The layout gives the party, tabs and game controls dedicated areas.
- Header: place, Time, Gil and the journal book.
- Tabs: Auto, Party, Map, Items, Key items, Extras, and « (hide the party).
- Left column: four party cards, each with a portrait, HP and MP. In battle they show the
  fight's numbers.
- Deck: Menu, Save, Load, Speed, Battles.
- Auto shows the enemies (name, HP) in battle, the map on the world map (map 0/1, not yet
  seen), and items in fields.
- Extras: High speed, No battles (holds `$1F6E` at 0 in the field), and the collection counts.
- Menu presses Y as the player's controller, or through the touch controller when there is
  none.
- Save and Load are not wired yet. The game's own save writes the container from a worker
  thread: `FF6_LOG_SAVE=1` logs the guest stack at each cloud write and read, and showed only
  the thread start (0x00B40C7C, 0x00B3CEC9).
- The game's main menu has Items, Abilities, Equip, Status, Quicksave (saves and quits to
  the title) and Save.

## 2026-12-01 (evening) M4: FF6-style launcher, save states, previews

**Save container** (game folder `userdata/data`, the same file in `userdata/cloud/data`; 147,280 bytes):
- Files 1–5 take 0x5210 bytes each from 0x70. Continue takes 0x6410 bytes from 0x19AC0. The slot
  CRC32 at +0 covers the bytes from +0x10 to the end of that slot. Names start at +0x1214 in a
  File slot and +0x2414 in Continue. Each slot's timestamp is at 0x23F10 + 8i (u64, Unix seconds).
- `0x004EF6F0` increments the revision at 0x44 and writes the container CRC32 at 0x60. The CRC
  covers 0x10 to the end with the four CRC bytes zeroed. Launcher restores do the same after
  backing up the container and restoring the full Continue slot. Files 1–5 load in place.
- Companion Save updates the saved play clock and calls `0x004E78A0` between frames. It keeps a
  snapshot once the matching container revision is readable and its checksums agree. Older kept
  states with omitted zero padding can be read if their full slot CRC32 matches.
- Companion Load restores the newest kept state inside the running game. The field loop tests
  `$59` and goes through its scene initializer, which reads the kept state through Continue.
  The native read borrows the in-memory Continue slot and restores its previous bytes afterwards.
  the game restored the saved position and play clock in Narshe Mines with the same game PID.

**Auto-load** (`FF6_AUTOLOAD=<c|1-5>:<seconds>`, `src/hle/ff6_sdl2.c`):
- **Mechanism:** synthesized controller events on the game's own pad. The first A waits for the
  title logo (`Flb/TitleLogo/Demo_TitleLogo.flb`); the rest wait for the title menu's layout
  (`Ui/Title/Title.flb`, loaded only after that first press).
- **Sequence:** Load Game is down, down (one down without a quicksave), A, then right, left (focuses the tab), down, A, then A until
  loaded. Load Game opens on File n itself (0.5.2, see "Load Game opens on the last saved file").
- **"Loaded":** the live play time matches the save's. The title plays the opening with its own
  party (Terra Lv 3, Wedge, Biggs), so a party alone proves nothing.
- **Tested:** the launcher's Save States -> File 1 loaded Narshe Mines at 0:13:47 after 6 presses.

**Launcher** (`Ff6Menu`, `MainActivity`):
- **Layout:** FF6's menu windows. Commands on the left with the glove cursor: Play (gold, grey
  until setup), Mods Options, Downloaded Mods, Save States, Settings, Game Files.
- **Right panel:** the newest save's party, with portraits from mods or main.obb.
- **Setup:** the catalog step is gone. Atma Weapon 2026's `URLs.ini` ships in
  `assets/atma/URLs.ini`, and an imported one still wins.
- **Game Files:** Repair deletes the downloaded mods, the extracted cache, the profile and the
  selection; saves are untouched.
- **Settings:** companion, aspect ratio, touch controls (Always, Never, or without a controller),
  previews import, and defaults.

**Previews:** all 359 comparison images were measured.
- 173 are 44x48 sprites. They enlarge sharply.
- 28 are wide strips: fonts 260x60, text boxes 500x94, battle portraits 470x113. They now stack
  (original above highlighted), so each gets the full width.
- Any picture opens full screen on a tap.
- The preset pictures are 230 dp tall (were 150).
- The Mods screen uses the launcher's look.

## 2026-12-02 M4: the companion acts in the game (touch battle menu, Auto, field items, sounds)

**How the panel drives the game** (`src/host/ff6_battle_menu.c`): presses on the game's first
controller, injected by the `SDL_PollEvent` shim (`ff6_pad_press`), with the menu's cursor read
after every press. Nothing is written into the menus.

**The battle menu** (the port's own C++ UI, not the SNES one; found with the `FF6_BMTRACE`
object-diff probe in `ff6_debug.c`):
- **Root:** `[0x01CA3F90]` (singleton, `0x00577E30`) -> `cBattleCommand` -> `+8` its model:
  `+0x18` the party slots' `cCharMenu`s, `+0x28` the action window, `+0x30` the command palette
  (`+8` the list window), `+0x90` the slot whose turn it is.
- **A character's menu model:** `+0x328` is 3 on its command list. `+0x32C` holds its buttons
  (SNES command IDs at the button model's `+0x1C`). `+0x33C` is the cursor.
- **Targets:** while one is chosen, the front of the button vector holds the targets' actor IDs.
  They are the party by battle slot for allies.
- **Windows:** the action window's `+0x248` is 1 while a target is chosen and `+0x2E8` while a
  list is up. The list window: `+0x154` entries, `+0x1A0` cursor, `+0x160` the item picked.
- **Command names:** read from FF6.exe's text table at file offset `0xCBF701`, by SNES ID.
  ID 0x1E has no name and the game hides it too.

**Auto** (switch on the battle view). Replaced on 2026-12-03: first by an Auto that pressed
Fight on the first enemy at 4× (e9f1564), then by the game's own Auto Battle (d46faf4; see
"2026-12-03 M6: Auto is the game's own Auto Battle" below).
1. A fallen ally and a Phoenix Down: revive.
2. An ally under 40% HP: the smallest healing item that covers it, or Magitek's Healing Force.
3. Otherwise Attack, or the first Magitek beam.

The enemy is not considered. A battle keeps its own item count, so Auto counts its own uses.
It checks the item the game picked. If an item fails, it attacks for the rest of the battle.
- **Tested:** Narshe Mines. It healed Biggs with a Hi-Potion, then beat three Wererats with
  Magitek.

**Items from the field, without the menu:**
- The Items menu's use (`0x00485790`) calls `0x004874C0`. That function checks the item would
  do something, has the game apply it (`0x004760C0` -> translated code at `0x006F2C00`), and
  returns 1 for "no effect". Otherwise the menu takes one from the place (`0x00476C10`).
- `0x004874C0` reads only the menu's battle slot (`+0x6042`) and party table (`+0x6054`, the
  singleton `0x00476040` returns), so a stand-in object carries them.
- **Side effect:** the effect runs the battle engine's translated code in the SNES RAM the field
  engine uses mid-frame. Unrestored, the field stopped taking input. So all of `$7E0000-$7FFFFF`
  is restored afterwards except the characters (`$1600-$184F`). The inventory is outside it.
- **Found with:** the `FF6_FUNCSAMPLE` probe, which spins on `g_cur_func` during an action.
- **Tested:** Potion on Biggs (34 -> 84/107, Potion gone), Hi-Potion on Terra (35 -> 77/77,
  place emptied). Walking still works afterwards.

**Sounds:** `0x004E0EF0(id)`. `0x164` is the menus' select sound (293 call sites). `0x152` is an
item used, as the Items menu plays it at `0x0048E376`. The panel plays select on the item and on
the party member, then the game's item sound when the item is used.

**Other pieces:**
- **The field menus' input:** `[0x01CA2418]` (`cTapGroupCtrl`): `+4` the active group, each
  group's cursor at `+8`.
- **The menu dispatcher** `0x004DDED0` runs while any menu is open; it is hooked at
  `0x0046C57B` (`ff6_companion_menu_open`).

## 2026-12-02 M4: launcher redesign and hardening; Play runs as a job

**Look** (`Ff6Menu`, `LauncherBackdrop`, `LauncherWallpaper`):
- **Windows:** translucent navy-to-midnight windows with a gold frame and serif gold titles.
- **Backdrop:** one of the game's six menu wallpapers, read from the mod overlay or main.obb
  (`Flb/Ui/Common/Common_Bg_Wallpaper_{a-f}.flb.gz`, ARGB at 0x60, cropped 24,212 1000x508). It
  is cached as JPEG in cacheDir and pans slowly under a shade, a vignette and drifting motes. It
  stays still when animations are off. Settings has Menu wallpaper: Random, 1-6 or None.
- **Home:** a gold Play card with the last save and the mods, then five menu rows that share the
  window's height (labels auto-size), and a page window on the right. The controller hints show
  only when a gamepad is attached. The launcher is immersive.
- **Dialogs:** the `Ff6Dialog` theme (`res/values/themes.xml`, gold accent) on a solid window,
  with a serif gold title and a gold positive button.

**Play as a job:**
- `PlayJob` (a singleton with a worker thread) does mods, then the build, then hands back the
  launch intent. Its state survives the activity, rotation and screen-off. `BuildService` keeps
  the process in the foreground with a 90-min wake lock while the job runs.
- **Notifications:** a progress notification with a Stop action. "Game ready, tap to start" (or
  the failure) is posted only when the launcher is not visible. The launcher starts a ready game
  on return if it is under 10 minutes old.
- **Progress:** `DeviceBuild.step()` maps `work/progress` and `build.log` to a label, a detail
  and a percent. The weights come from a full build: FF6 lift 2-59%, msvcp 59-69%, ftgl 69-72%,
  compile 72-99%, link 99%.
  - The FF6 lift is measured by `[*] n/m lifted` lines, one per 4 MB chunk, 80 in a full lift,
    because function counts are far from linear in time.
- **ETA:** the stage's own pace after 15 s, or else the last full build's time
  (`full_build_ms`) minus elapsed.
- **Guards:**
  - Stop asks first.
  - A first build checks for 1.5 GB free, less what `device-build` already holds.
  - A missing FF6.exe is reported before any work starts.
  - A failure shows what happened, with Retry and View log. Finished steps are kept, so Retry
    does not repeat them.
  - If the process died mid-build, the next launch says so (the `play_running` pref).

**Hardening** (MainActivity):
- Menu rows disable while a job runs, a catalog imports or a save loads.
- Taps are debounced at 400 ms, and a new dialog replaces the open one.
- Reads and writes run on two executors that are shut down in onDestroy.
- The game folder is re-checked on resume after 60 s, and a stale `:game` process is ended before
  a start.
- The state is kept across process recreation (page, preset, pending access or load).
- Config changes re-render only on a size, density or uiMode change.
- **Controller:** A/B/START, left and right between the menu and the page, and B backs out of
  each level.
- **Device notes:**
  - Send `KEYCODE_WAKEUP` before injected keys. A key that lands just as the screen times out
    ANR'd the activity ("no focused window").
  - The first tap after a wake is swallowed.
  - Custom-background focusables need `setDefaultFocusHighlightEnabled(false)`.

**Tested on the test device:**
- Home, Mods, Save States (load and delete), Settings, Game Files with the log, and setup steps.
- A forced FF6 relift with Stop.
- A screen-off rebuild (179 s, with cached objects): the ready notification appeared, and the
  game auto-started on wake.
- After a killed process, the next launch reported it.

## 2026-12-02 M4: the welcome page (first start only)

**Who sees it:** `MainActivity.firstRun()` runs in onCreate, before anything writes a setting. A
fresh install has an empty `ff6recomp` prefs store, no `ff6companion` prefs, no `device-build`
folder or build log, no downloaded mods, no game log, no kept states and no developer `game/FF6.exe`.
Anything else (an update keeps the app's data) sets `welcomed` at once, so returning players never
see the page, even after clearing mods or builds. Begin or Look around first also sets it. Leaving
with Back does not: the page shows again on the next start.
- **Developer:** `am start -n <package>/com.ff6recomp.MainActivity --ez welcome true` shows it
  anyway without resetting anything.

**Page:**
- **Left:** "Welcome to FINAL FANTASY VI", one line on what this is, the gold Begin card (the
  Play card's look, glove on it), and "Look around first".
- **Right:** "What you need": your own 2015 Steam copy (not the Pixel Remaster); about 2 GB free
  (the device's free space shown, red when short); about 10 minutes once. Also "How do I copy the
  game?" (Steam > Manage > Browse local files, USB file transfer, internal storage) and the
  no-game-data note.
- **Controller:** A with nothing focused (touch mode) presses Begin, START presses Begin, B leaves
  the app.

**Setup changes:**
- **Step 1:** numbered copy steps, Choose game folder in gold until a folder is chosen, Help
  copying, and the verified folder in green with a check.
- **All files access is asked in step 1, not at Play.** Next becomes "Allow access" with a note.
  On return it carries on to step 2 (pending `setup`) or says access is still missing.
- **Step 3:** Press Play to prepare the mods, build the game, and start it. The page matches the
  progress card's stages and includes a low-space warning.
- **Preset picker:** "Keep current choices" no longer shows empty preview frames.

**Tested on the test device:**
- The user's install is a returning user: `welcomed` was set on the first launch and the main menu
  showed.
- An isolated installation exercised the first-run flow. It showed the welcome
  (no prefs written until Begin), the welcome again after a restart, Begin into step 1, step 1 again
  after a restart, the folder picker with verification and the Allow access path (not granted), and
  Look around first. It was uninstalled afterwards.
- The user does not want Android emulators on their PC. Clean-install tests use a temporary
  package on the test device.

**Preset step gallery** (`PresetPicker`, 2026-12-02 late):
- **Pages:** each choice shows Original vs changed, one option per page, using the first preview
  picture for each option the preset changes. The most visible options come first: party sprites,
  Terra, both portrait sets, title screen, font, interface, battle backgrounds, monsters,
  wallpaper, world map. Page with ‹ ›.
- **Under the pictures:** "Changes N things: …", which also counts music.
- **Keep current choices:** shows the player's real mix. `AtmaOrder.current(selection)` maps the
  saved files back to option values, the same rule the Mods screen uses.
- **How choices map:** `AtmaOrder.normalize` maps preset keys to option keys (the grouped Kefka
  and difficulty options). `AtmaOrder.original` is the choice that installs no files.
- **No more black frames:** a frame says "Loading…" while it decodes, and "Picture unavailable"
  or "The original has no picture" when a picture is missing. Decoded bitmaps are cached (24).
- **Without the imported release (any fresh install):** the pictures exist only in the Atma
  Weapon 2026.2.2 installer, which Nexus Mods serves only to signed-in users, so the app cannot
  fetch them. The gallery area explains this and offers "Get it on Nexus Mods" (browser, files
  tab) and "Import the ZIP" (the existing catalog import, which re-renders the step with
  pictures). The changes line still tells the presets apart.
- **Default choice:** a first setup with no mods chosen opens on the first preset (Remastered), so
  its pictures show first. "Create your own" is still the way to the original game.

## 2026-12-03 M4: widescreen, autosave and battle speed; review fixes

Codex added widescreen, autosave and the R3 battle speed in 3b9f310. A review the same day found
gaps in each. This entry describes the features as they are after the fixes.

**Widescreen** (`src/hle/ff6_opengl32.c`; launcher Settings > Aspect ratio > Widescreen (16:9),
which sets `FF6_WIDESCREEN=1`):
- **When:** on the field and the world map, once play time runs. Battles, menus and the Continue
  prompt stay 3:2.
- **Viewport:** the scene renderer's (0x0045F030) full-height viewport takes the whole window when
  the window is wider than 3:2.
- **Field projection:** the 480x320 `glOrtho` grows by the same margin on both sides, so the camera
  center and the pixel scale stay.
- **Tiles:** the tile renderer (0x00449430, called at 0x0044ACCB, 0x0044ADF4 and 0x0044AF08)
  submits only 16 columns. It is called again for the columns left and right of them, scissored
  to the new areas.
- **HUD:** the HUD reuses the field projection, so it is put back when the HUD switches viewports.
- **World map:** its perspective arrives as a matrix (`glLoadMatrixf`/`glMultMatrixf`; the game
  imports no `glFrustum`). On the wide viewport, its x row is scaled by 480/(480+2*margin): the
  vertical view and the proportions stay, and the sides show more of the map.

**Autosave** (`src/host/ff6_companion.c`, `SaveStates.java`, `GameActivity.java`):
- **What was wrong:** Codex's version wrote the Continue slot through Quicksave every 60 s. It
  also saved in the opening and in events, and it overwrote a quicksave the player made on
  purpose. It had no setting and no notice.
- **When it saves:** only on frames where the game itself would let the player open the menu,
  so the same rule as the game's Quicksave. Two hooks mark those frames:
  - Field: CheckMenu `sub_008285B0` (called by the field loop at 0x006F6041) reaches 0x0082931E
    only after its checks pass: $59, $56, $84, $4A, $055E, the map checks, the event PC ($E5/$E7),
    $1EB8 and the $0803 object.
  - World map: `sub_006DFD00` reaches 0x006E07D8 when $E5, $E3 and $E9 allow it.
  - `menu_allowed()` is true for two frames after either. It also must not be in a menu, a battle,
    a reload, or the Continue prompt, and the party must exist.
- **Triggers:** every 60 s of play, and on Home (`SDL_APP_WILLENTERBACKGROUND`, on the game
  thread, written at once). If the game cannot save at that moment, it saves at the next frame
  where it can.
- **Where:** its own file, `files/states/autosave.ff6slot` (Continue-sized), so the game's
  Continue slot and the five files are never changed by it.
- **How:**
  1. Copy the save container.
  2. Hook the container write at 0x004EF73B (`sub_004E2E30`) so it returns success without
     writing.
  3. Call Quicksave.
  4. Copy out the new Continue slot.
  5. Put back the container and the save manager's next-copy index ([0x01438B98+0x10]).
  6. A thread writes the file: a temporary file, fsync, then rename.
- **Loading it:** the Save States page lists "Autosave".
  - If the container's Continue slot is empty, the autosave is written into it, as for the
    kept states.
  - Otherwise the game starts with `FF6_CONTINUE_FILE` and `FF6_AUTOLOAD=c...`.
    `continue_read` puts the autosave into the in-memory Continue slot. The original comes back
    once the game is loaded, or when the Continue prompt is declined. Continue on disk does not
    change.
- **Setting:** Settings > Autosave (Every minute / Off), `FF6_AUTOSAVE=0` for the game alone.
- **Notice:** the game screen shows "Saved" at the top right for about two seconds after each
  autosave (`nativeAutosaves`, polled every 500 ms). A save on Home shows none.
- **Companion:** the companion's Save follows the same rule: "Can't save right now: wait until
  you can move".

**Battle speed:** R3 in a battle toggles 4x speed; the companion's Speed toggles the same thing.
It stays on for later battles but applies only in battle. The matching R3 release is consumed,
even if the battle ended between press and release.

**Review fixes:**
- **Rename:**
  - Log tags are now `AtmaRecomp` (`BuildInfo.LOG_TAG`, the native tags), and so are the
    wake-lock tags.
  - The APK is named by `base.archivesName` (the root project's name): `AtmaRecomp-debug.apk`.
    This replaces AGP's internal `VariantOutputImpl`.
  - The package id stays `com.ff6recomp`, so installs and saves carry over.
- **Build cache:**
  - `build_on_device.py` is no longer part of `compile.version` or `lift.version`, so editing it
    rebuilds nothing.
  - Its `LIFT_FORMAT` and `CHUNK_BYTES` are part of each module's lift stamp.
  - `COMPILE_OPTIONS` already name the objects folder.
  - The first build after this update is a full one.
- **Lifter completion:** the lift loop checks every lifter once more after the last one exits.
  Before, a lifter that stopped between two checks could leave a stale `lift_stats.json` to be
  read and the module stamped as lifted.
- **Launcher:** a press of Play, Load or Choose game folder during the folder re-check (about a
  second on return to the launcher) shows "Checking the game folder…" and runs when the check
  ends. Before, it did nothing.

## 2026-12-03 M6: Auto is the game's own Auto Battle (Codex, d46faf4)

The 2015 port has its own Auto Battle: a button in the battle screen, and X on a controller. The
companion's Auto now is that switch. Before, Auto pressed the commands itself (Fight on the first
enemy, e9f1564), separately from the game's Auto Battle.

**What the player gets** (`src/host/ff6_battle_menu.c`, `CompanionView.java`):
- One setting, `g_auto`, with two controls that always agree:
  - the companion deck's sixth button, **Auto** (Auto: On / Auto: Off), at any time;
  - the game's Auto Battle button in a battle (X, or a tap).
- It stays on from battle to battle until the player turns it off.
- Battles run at 4× while it is on. `ff6_companion_frame` uses 4× in a battle when Battle speed
  (R3 or the companion) or Auto is on. The pad presses follow the speed (`ff6_pad_speed`).
- The Auto button on the companion's battle view is gone. Its state is in the main snapshot
  (`"auto"`), so the deck shows it outside battles too.
- Log lines: `auto-battle: on|off (companion)`, `auto-battle: on|off (game button)`.

**Who acts:** the game's Auto Battle chooses every action. `auto_turn` only presses A:
- between turns (no command menu open);
- when every enemy is at 0 HP. The game can leave a command menu active under the victory
  message, so this keeps the victory messages moving.

It presses nothing while the companion's battle menu has a request pending, or once the whole
party has fallen.

**The game's switch:**
- The getter is `0x004ECFE0` and the setter is `0x004ECFF0` (thiscall, one byte argument).
- Both are called on the battle manager (`sub_004ECBB0`) + 0x618.
- The flag is byte 1 of the object that +0x618 points to.

The game calls the setter from three places, and the game's battle start reads the flag. All four
are hooked (`ff6_battle_auto_install`, from `ff6_boot.c`):

| Site | What the game does there | Hook |
|---|---|---|
| 0x0057B7D9 | The Auto button's tap handler (`0x0057B790`) sets the flag after it updates the button graphic | Copies the new value into `g_auto` |
| 0x00570E5C | Battle start reads the flag to set up the button graphic | Calls the setter with `g_auto` first |
| 0x00586164 | `sub_0058B040` decides whether the battle update turns Auto off. If so, it calls the setter with 0 (0x00586175) and plays the button's off animation | While Auto is on, returns 0 so it stays on |
| 0x0058824A | `sub_005881C0` (called at 0x005868A3 and 0x005868B0) discards the party's recorded actions, then calls the setter with 0 | Passes `g_auto` instead of 0 |

`sub_0058B040` returns 1 (turn Auto off) unless one of two things is true:
- the 16-bit ID at `[0x012EE8C0]` is one of 0x0D, 0x19, 0x1A, 0x24, 0x28, 0x59, 0x5A or 0x60;
- `0x00477710` (bit 4 of a byte per party slot) is set for someone in the party.

This stock reset is why the game's Auto Battle went off after a won fight. The eight IDs have not
been identified.

**Companion to game** (`sync_auto_button`, on the game thread, every frame of a battle):
1. Find the game's Auto button: `[0x01CA3F90]` → `cBattleCommand` → its battle model → +0x38,
   the button (vtable 0x01256C50).
2. Its model (+8, vtable 0x01256C58) holds whether it is lit at +8.
3. Its control (+0x10, vtable 0x01257284) has the tap handler (vtable 0x0125726C) at +8.
4. When the lit state differs from `g_auto`, call the stock tap `0x0057B790` with
   ecx = control + 8. The flag, the icon and the recorded actions then change together, as for a
   real tap.
5. `g_syncing_auto` keeps the tap hook from echoing this back into `g_auto`.

**Tested** (2026-12-03, using a copy of the save):
- The companion switch works in the field.
- The next battle started with the game's Auto Battle lit.
- Two wins in a row with Auto still on; the second battle ran at 4× without another tap.
- X in a battle changed the companion switch, and the companion switch changed the game's
  button.
- The victory messages ("Earned 21 EXP") cleared, and the game returned to the field with Auto
  still on.

**Known gaps:**
- The deck's Battle speed button shows only its own switch. It does not light up while Auto
  plays a battle at 4×, and R3 has no visible effect while Auto is on.
- While Auto is on, the stock reset never runs. If the game turns Auto off in some battles for a
  reason of its own, that reason is overridden too.

## 2026-12-03 M6: battle speed 1x to 4x

Battle speed was on/off (1x or 4x). It is now a level from 1x to 4x (`src/host/ff6_companion.c`).
- **Setting:** `g_battle_speed`, 1-4. It stays for later battles and applies only in battle.
  `ff6_companion_frame` uses it in battle, or 4x while Auto is on, whatever is chosen.
- **Controls** (`ff6_set_battle_speed`):
  - R3 in a battle (`battle_speed_event`, `ff6_sdl2.c`) and the companion's Battle speed button
    step it: 1x, 2x, 3x, 4x, then 1x again (value 0).
  - Extras has 1x, 2x, 3x and 4x as choices and sets one directly (`FF6_PANEL_SPEED` value 1-4).
- **How it speeds up:** as before, `apply_speed` divides every frame period by the speed and
  turns vsync off above 1x. The companion's pad presses follow (`ff6_pad_speed`). The play clock
  runs at the same speed.
- **Feedback:**
  - The game screen's corner notice (the one that says "Saved") shows "Battle speed N×".
    `GameActivity.watchNotices` polls `nativeBattleSpeed` every 250 ms. That call returns the
    level, with 0x100 set while Auto is on, so the notice adds "Auto plays at 4×" then.
  - On the companion, the button reads "Battle N×" and is lit above 1x.
- **Snapshot:** `"battleSpeed"` is the chosen level.
- **Log:** `battle speed: Nx chosen` for the setting, `battle speed: Nx` when the speed in use
  changes.

**Tested** on the test device (2026-12-03, on a copy of the save):
1. In Narshe Mines, the companion button stepped 1x to 2x. Extras then set 3x, then 2x.
2. The next battle started at 2x. R3 then stepped 3x, 4x and 1x, each logged and shown in the
   corner notice.
3. Auto on gave 4x. R3 under Auto chose 2x without changing the 4x, and the notice read
   "Battle speed 2× · Auto plays at 4×".
4. Auto finished the battle and the speed went back to 1x in the field.

## 2026-12-03 M5: the first build in about 4 minutes (duplicate bodies folded)

**Why the first build was slow:** the amount of work, not the scheduling. A first build on the
test device (screen off, all 8 cores) took 440.6 s: 115 s translating, 324 s compiling, 1 s linking. The
cores were busy until the end (42 files finished in the last 30 s).
- 19 of FF6.exe's 129 device files were each one copy of the 0x005DC9C6 interpreter (99,000
  lines, 5.4 MB of C). One compiles in 37.5 s on a mid-performance core with the screen off, against
  8.6 s for an ordinary 2.8 MB file: about a third of the compile, and about a fifth of the
  translation.
- The 77-entry region already held most of the interpreter's entries. 18 more each had a copy:
  - 11 start a block in the middle of a region block (the region runs straight through their
    address), or add blocks before it (sub_005DC6C0's prologue).
  - 7 start in the middle of an instruction: false starts (below).
- With the display off, the system reduced CPU frequencies and parked idle cores.

**False starts** (`tools/ff6_exclusions.py`, `config/exclude.txt`):
- **Rule:** a "start" entry is excluded when both hold:
  - it begins inside an instruction of every catalogued block around it;
  - nothing reaches it: no call, no jump or fall-through from another function, no stored
    pointer, and no relocated pointer in code.
- **Why they exist:** the prologue scan matched operand bytes. They decode as junk (`int 1`,
  `retf`, `mov word ptr [eax-0x35], cs`) until they fall back into the real instruction stream.
- **Found:** 42, 7 of them interpreter copies. The 6,417 alias exclusions are unchanged.
- **Not pointers:** 0x005E06F4 and 0x005E93E5 appear as immediates at 0x0042AFCE, but without
  relocations. They are constants (16 bytes then loaded into xmm0); FF6.exe relocates every real
  pointer in its code (596,370 relocations).

**Overlapping bodies lifted once** (`tools/run_lift.py`, `find_regions` and `Partition`):
- **Grouping:** bodies of 64 blocks or more join a group when they share at least 90% of the
  smaller one's code. Groups are found in address order, against each group's union.
- **Taking in a member** (largest first), only if all of these hold:
  - its blocks and the group's can all be cut at every block start and end in the group, at
    instruction boundaries;
  - no cut comes after an `ftst` (its flags do not reach the runtime copy);
  - the union stays within 1.25x the largest member.
  A member that does not fit keeps a body of its own.
- **Lifting:** the region is lifted from the cut blocks, with the members' jump targets combined.
- **Why cutting is safe:** lift32 lays blocks out in address order, so the first part falls
  through into the second. A block start reads the flags from `_flag_a`/`_flag_b`/`_flag_k`,
  which every flag setter writes. A jump from one member's code into another's becomes a `goto`
  instead of `RECOMP_ITAIL`; the locals carry over, which is closer to x86.
- **Result:**
  - FF6.exe: 70 regions with 384 entries (from 22 and 202).
  - The interpreter region holds 88 entries in one 1,167-block body (5.44 MB of C).
  - msvcp120: 3 regions. ftgl: 4.

**Compile order** (`tools/build_on_device.py`): each free slot compiles the largest lifted file
waiting. Taken in the order the lifter finished them, msvcp120's largest files (estimated at a
third of their real C) once finished 18 s after the rest.

**Measured** on the test device (screen off, 8 cores, from an idle start, into scratch folders):

| | Before | After |
|---|---|---|
| First build | 440.6 s | 246.3 s |
| Translating | 115 s | 89 s |
| Compiling | 324 s | 156 s |
| Files compiled | 150 | 108 |
| FF6.exe C | 364 MB, 7.15M lines | 246 MB, 4.85M lines |
| Objects | 445 MB | 308 MB |
| libff6game.so | 158 MB | 113 MB |

- 0 lift failures and 0 region entries without a label.
- Unimplemented instruction sites went down by 8: junk decodes of the false starts.
- With 4 cores (what Screen off uses), the new first build took 301.5 s: 80 s translating, 220 s
  compiling. Translating was faster than on 8 cores (89 s): the last lift workers to finish ran on
  the slow cores.
- **Launcher text:** the setup pages, the build dialog and the README now say 4 to 5 minutes:
  about 4 with Fast, about 5 with Screen off. They said 7 to 9.
- **Progress bar:** translating now ends at 30% of the bar, not 20% (`DeviceBuild.TRANSLATED`). It
  took 36% of the 8-core build and 27% of the 4-core one.

**Tested** on the test device:
- Installed in place. The benchmark's build was reused, so Play only relinked (0.7 s).
- On a copy of the save:
  1. Continue in Narshe Mines.
  2. A battle at 2x, then Auto at 4x to the win.
  3. Back in the field, then the menu.
- No stop or unimplemented site in the log.

## 2026-12-03 M4: main menu hardening pass (welcome page to Game Files)

A full pass over the launcher: the welcome page, the three setup steps, and every main menu option
(Play, Mods Options, Downloaded Mods, Save States, Settings, Game Files). The code was read first,
then each option was used on the test device.

**Fixed:**
- **Play's line went stale.** "Custom mods (2 files)" stayed after Repair, and after a mod change
  made while Settings, Save States or Game Files was open. Only the Party page refreshed it. Now it
  is refreshed after each folder check, on return to the launcher and when a Play job ends,
  whatever page is open.
- **Backing out of setup's Customize mods lost the mods.** Customize starts from the original game
  and saved an empty selection before its group pages opened. Backing out of them left none. The
  choices from before Customize now come back.
- **Save States put Continue last,** under five File slots, most of them empty. It now follows the
  autosave. An empty Continue stays at the end.
- **A rebuild of a few files said "about 4 minutes left" at 98%.** Before a stage has its own pace,
  the estimate now uses what is left of a full build: the full build's time times the share left.
- **The build question gave first-build minutes for every build.** "About 4 minutes" and "about 5
  minutes" now appear only for a first build.
- **The Screen off note said the screen turns back on when the game is ready.** It stays off, and
  the game waits for Start game. The note now says so. The ready card said "Starting with your
  mods" while it waited; it now says "Ready with your mods".
- **Wallpaper race:** a slow read of an earlier choice could replace a later one, such as None.
  Only the latest request is applied now.
- **Android 16 and Back:** targetSdk 36 turns predictive back on there, which skips
  `onBackPressed` and `KEYCODE_BACK`. That would bypass the Stop question, the setup steps and the
  game's own Back. `android:enableOnBackInvokedCallback="false"` keeps them. This path still needs validation on Android 14 and later.
- **Small fixes:**
  - "Delete mods (N on this device)" now counts down as mods are deleted.
  - Game Files says "No mods", or kB for small mods, not "0.0 MB of mods".
  - It says "Run setup" before the first setup is done.
  - Mods Options' "Replace your current mod choices?" uses the launcher's dialog style.
  - A fresh install's estimate before the first build is 5 minutes, not 8.

**Tested on the test device:**
- **The installed app:**
  - All options were tried, then put back: Mods Options groups and the comparison dialog (Cancel
    keeps the choice), To download, Add mod file (picker, then back), and Delete mods (Keep).
  - Save States: rows and order. Every Settings toggle, cycle and dialog. Notifications (system
    page). Restore defaults (Cancel). Choose game folder (picker, then back). Run setup again: Help
    copying, the preset gallery, then B back to the menu.
  - The controller: D-pad, A, B, and Right into a page.
  - The save, the autosave, the mod selection, the profile and the launcher's settings were
    checked against a backup by sha256 afterwards. All matched.
- **A temporary second package for a fresh install:**
  - The welcome page, its copy help, and "Look around first": every page with no game folder.
  - Setup: a game folder (copied into the package's own folder), Customize mods with two small
    mods (an archive and an exe patch), and backing out of Customize (the mods came back).
  - Play: the notification permission, the mods downloaded, the build question, Screen off.
  - The first build took 287.6 s with the screen off: 4:51 for the whole of Play, mods included.
    Woken afterwards, the launcher showed "Ready to play" with no automatic start. Start game
    reached the title with the mods (1 overlay, 1 exe patch).
  - Save States: Continue first, a kept state deleted, File 1 loaded.
  - Settings: changed, then Restore defaults.
  - Game Files: both logs downloaded to Download/AtmaRecomp, and Repair (the mods and the selection
    were gone, and Play's line said "Original game").
  - A broken local mod: "Could not get the mods ready", then Retry and Back. It was deleted from
    Downloaded Mods, and its selection went with it.
  - Partial rebuilds (4 and 40 files): Fast started the game by itself when ready. Stop
    mid-compile left no compiler running and kept the finished objects; the next Play finished the
    rest.
  - The fixes above were checked again on an update of this package.
  - Afterwards the package was uninstalled. Its Android/data folder is gone, and so are its two log
    downloads (deleted through MediaStore) and five of its old compile-timing scripts from this
    morning in /data/local/tmp.

## 2026-12-04 M6: in-game and companion hardening pass

A pass over the running game: the game screen (`GameActivity`), the second screen
(`Companion`, `CompanionView`), and the native side behind them (`ff6_companion.c`,
`ff6_battle_menu.c`, widescreen in `ff6_opengl32.c`, touch controls). The code was read first,
then each part was used on the test device, on a copy of the save.

**Fixed:**
- **The companion's Battle speed button hid Auto's 4×.** With Auto on, battles run at 4× whatever
  speed is chosen, but the button still showed the chosen speed (or nothing at 1×). It now lights
  up and reads "Battle 4×" while Auto is on. A tap then still steps the chosen speed and says what
  it is for: "3× once Auto is off". Auto off brings back the chosen speed's label.
- **The companion's Auto button gave no feedback but its label.** It now says "Auto on: battles
  play at 4×" or "Auto off".
- **The top screen's speed notice ran into the field's hint window** in widescreen ("Battle speed
  3× · Auto plays at 4×" is wider than the room right of that window). It now reads "Battle speed
  3× · Auto: 4×".
- **Load could stay busy for the rest of the session.** After the game takes a load request, the
  wait for it to finish had no end. If the reload never finished, Load and Save stayed dead. It now
  gives up after 30 s with "The game has not finished loading".

**Tested on the test device** (Narshe Mines, widescreen):
- **Companion deck:**
  - Battle speed stepped 1× → 2× → 3×, logged and named by the top-screen notice.
  - Auto on and off, with the new label and notes.
  - Save: "quicksave submitted", a new kept state. Load: back to the saved tile and play time
    after a walk, "field reload complete" and the camera centered.
  - Menu: the game's menu opens; B closes it.
  - Battles: Half, None, Double, Normal, each logged.
- **Auto in a battle** (random battles on Double, 2× chosen): the battle ran at 4×. The deck showed
  "Battle 4×" and the game its own Auto mark. Back on the field, the speed returned to 1× and Auto
  stayed on.
- **Autosave:** periodic saves were 60 s of play apart. Home
  wrote "autosave: background" at once.
- **Leaving and returning:** after Home the game resumed where it was ("system resume"). The clock
  and the session's settings (speed, Auto, Battles) were kept, and the companion came back.
- **Touch controls at 3:2** (Settings: Original, touch always): the toggle, L, R, Select and Start
  sit in the 150 px bars. The D-pad and face buttons go over the picture's lower corners, as
  designed when the bars are narrower than the clusters. Touch OK answered the Continue prompt;
  holding the D-pad walked three tiles.
- **Widescreen:** the Narshe Mines, the opening's scenes (maps 23, 20, 244, 18, 19) and Narshe
  with its guards fill 16:9 with no seams or missing columns. The hint window, dialogue window and
  dash icon keep their 3:2 places, and menus and battles stay 3:2. Not reached: the world map (the
  2015 opening never uses it, and every save on hand is earlier than the first world-map visit), a
  camera stopped at a map's left or right edge, and a sprite inside the side areas.

**Notes for testing:**
- `am start … --ez autoplay true --es autoload c` (or `a`) without `:<seconds>` can report "the save
  is loaded" while the Continue prompt is still up: with no expected play time, the title's own
  party passes the check. The launcher always passes `:<seconds>`, so players never see this.
  Answer the prompt by hand in such tests.
- An icon tap returns to a running game only when its task was started from the icon. After a
  test's `am start -n …MainActivity`, the icon puts a second launcher on top of the game (Back
  reveals the game). Play from that launcher ends the old game process first (`endStaleGame`).
- Run destructive save tests against isolated game data, and verify the original saves afterwards.


## 2026-12-04 M6: hardening pass 2 (current party, unimplemented sites, frame rate, controller buttons)

**Current party (companion field items).**
- The snapshot's `cparty` read `$1A6D`, which is not the current party in this port, so it was
  always 0. The companion's field items then offered the first party's members, which is wrong in
  split-party scenes.
- The game's party table (0x00476040) has SNES `$1600` as its base and keeps the current party at
  +0x6F5, i.e. `$1CF5` (`CURRENT_PARTY`, `src/host/ff6_companion.c`).
- Its slot lookup (0x00475D50) counts a member's party value 4 as 3. The snapshot numbers members
  the same way (`party_number`).
- On the test device: `cparty` 1, with Terra, Wedge and Biggs in party 1.
- Not tested in a split-party scene: no save on hand reaches one.

**Unimplemented instruction sites: none reachable.**
- `bsr` and `lock cmpxchg` were already lifted.
- The real ones left are SSE4.1:
  - `pmulld` (FF6.exe 0x0041F4BA, 0x0041F4C9);
  - `pmaxuw` (ftgl 0x10132525…).
- Both sit on vector paths behind the CRTs' `cmp __isa_available, 2` (FF6.exe 0x01CAE2E8, ftgl
  0x10179790). The CRT sets 2 only when cpuid reports SSE4.2, and `ff6_guest_cpuid` reports SSE2
  only.
- Everything else is data decoded as code:
  - FF6.exe `fisttp` 0x004DE4C1 and 0x004FFD09;
  - the `int`/`aaa`/`salc`… sites;
  - msvcp120's `fbstp`/`pmuludq`/`ficomp`/`fcmovnb` (its .text starts with merged data).
- The explanation is a comment above `recomp_unimpl` (`src/host/ff6_runtime_hooks.c`), not in
  `portable_guest.h`. That header is part of the kit's compile key, so editing it makes every
  device recompile the game.

**Frame rate.**
- The log line "N frames presented" now carries:
  - the measured rate;
  - the slowest frame;
  - frames over 25 ms;
  - the scene (`ff6_companion_scene`: battle, world, field);
  - how many frames are shown.
- test device, Narshe Mines, widescreen:
  - field: 59.7 fps, slowest frame 22–40 ms, 0–4 frames over 25 ms per 1024;
  - battle at 1×: 59.7 fps, 1–3 frames over 25 ms per 1024.
- **Battle speed was capped by the display.**
  - The speed divides the frame limiter's periods. Android's buffer queue blocks each swap at the
    panel's refresh rate whatever the swap interval, so 4× (Auto) presented 119.8 fps on the
    test device's 120 Hz screen, which is 2× real speed.
  - On a 60 Hz screen, 2–4× would not have sped up at all.
- **Fix:** `ff6_sdl_present_every(n)` (`src/hle/ff6_sdl2.c`, set by `apply_speed`) shows one frame
  in n and skips the swap for the others. `ff6_gl_pre_swap` still runs every frame. The game runs
  60×n frames a second and the screen gets 60.
- Checked on the test device (in battle, waiting for commands; 0 frames over 25 ms in each):

  | Speed | Game frames/s | Frames shown |
  |---|---|---|
  | 2× | 119.9 | 1 in 2 |
  | 3× | 179.8 | 1 in 3 |
  | 4× | 239.1–239.4 | 1 in 4 |

  - The battle drew correctly.
  - Auto won a battle in about 4 s.
  - Back on the field: 59.7 fps, 1 in 1.

**Controller buttons (launcher Settings).**
- What it does:
  - Each game function moves to another button: Confirm A, Cancel B, Hint/Auto battle X, Menu Y,
    L, R, Start, Select, Battle speed R3.
  - The button it takes gives its old function back, so the map stays a permutation.
  - "Standard layout" and Restore default settings reset it.
- `PadMap.java`:
  - stores `pad_map` as "function=button" Android key codes, only the moved ones;
  - `PlayJob` passes it to the game.
- `GameActivity.dispatchKeyEvent` rewrites a physical controller's `KEYCODE_BUTTON_*` before SDL
  reads it, so the game, R3's battle speed and the game's own button handling need nothing new.
  - The touch controller has its own labelled buttons and is not remapped.
  - The companion's Menu button presses whichever button now has Menu.
- The game has its own per-device map in `userdata/settings.bin`, which the 2015 launcher's Input
  Configuration edited (loader 0x005CBB30). It is unused here; this one applies to every
  controller.
  - The file holds records for the keyboard, "Xbox Wireless Controller" and the touch pad.
  - Each record has 25 actions indexed like SDL's buttons.
- Checked on the test device:
  - A and B swapped: B confirmed and A cancelled, through the menus.
  - Menu on X (Hint goes to Y): physical X opened the menu, B closed it, the companion's Menu
    button still opened it, and Y hid the hint banner.
  - The dialogs and the Settings row ("Hint on Y, Menu on X") were screenshotted.

**Seen, not changed:** after backing out of a submenu (Items) to the top of the main menu, the
first B is ignored and the second closes the menu, with or without a remap. A freshly opened menu
closes on the first B (3 of 3).

**Not done (needs a later save than the Narshe Mines one):**
- the companion's battle commands other than Fight/Item (Magic tabs, Blitz, Bushido, Lore, Rage,
  Dance, Throw, Tools), enemies by name, a party of four;
- field items other than Potion;
- a split party;
- widescreen on the world map, at a map's edge and with sprites in the side areas.

## 2026-12-04 M6: loading a save from Save States (the cover, speed, sound)

**Reported.** "Loading your save…" stayed up while the game's music played. Seen during a test
that passed the wrong play time (a value greater than the stored play time): the autoload could not
confirm the load, pressed A 30 times (about 45 s), and the cover waited for that.

**Why there is a cover at all.** The 2015 game can only enter a save through its own title: company
logos, the title, Continue or Load Game, then "Load this data?". Save States presses those for the
player (`FF6_AUTOLOAD`, `src/hle/ff6_sdl2.c`); the cover hides the title and the presses. An
instant load (straight into the field) would need the title's state machine reverse engineered: the
companion's in-game Load restarts a running field loop (`$59`, Continue mode 9), and at boot there
is no field to restart. The scene initializer 0x00827680 has ten callers; not pursued.

**Where the time went (test device, autosave in the Narshe Mines).** Tap to game start 1.4 s (3 s when the
launcher relinks after an update), game start to first frame 0.26 s, company logos 3.7 s, title
to loaded 5.3 s (the autoload's fixed waits: 1.5 s for the logo, 1.2 s for the menu, 1.5 s after
each A). About 13 s in all.

**Changes.**
- `ff6_sdl2.c` autoload: while it runs, the whole game runs at 8x (`ff6_companion_boost`, the
  battle speed's frame limiter and one-in-N presenting) with its sound off (`ff6_audio_mute`). Its
  waits count game frames (90/72/90/27, hold 8), so they shrink with it. The first A is pressed
  again if the title's menu has not come within 240 frames (it would wait forever before). It
  gives up after 30 presses or 15 s, with speed and sound back.
- `ff6_xaudio2.c`: muted buffers are written as silence; after the mute the sound fades in over
  0.3 s. Each buffer is shaped once, when the writer takes it.
- `GameActivity`: the cover reads the log incrementally (a 6 KB window on its end could lose
  "first frame presented" under a burst of mod lines, and then the cover never went). It names the
  save (`EXTRA_AUTOLOAD` carries `|<place>` from the launcher; the game never sees it), shows a gold
  spinner, fades out, holds the controller back while the autoload presses, and goes 20 s after
  the first frame (60 s after start) whatever the log says. The game's window is black from its
  first frame (`Ff6Game` theme), not grey.

**Measured after (test device).** Logos 0.63 s, title to loaded 1.1 s: loaded 1.75 s after the first frame,
about 4 s from the tap (3 runs: 1746, 1744, 1750 ms). The first audible sound is 9 ms after the
unmute, in the field. A wrong play time (`c:9999`) now ends in 7.3 s with speed 1x and sound
back, the party where the save put it. Play without a save is unchanged (logos at 1x, title music).

## 2026-12-04 M6: the Settings page and in-game settings

**Asked.** "Improve the setting page options. Implement must have features that is needed for a
great recomp... control keybind, resolution, and more. Focus on UX." Then: "implement an in-game
side swipe to have access to the settings while playing the game."

**Settings page** (`MainActivity.pageSettings`, `GameSettings`):
- Sections: Display, Controls, Gameplay, Sound, Second screen, Launcher.
- Each row has a name, a one-line description and `‹ value ›`. ◀ ▶ step the value in place; A or
  a tap opens a single-choice list with a detail line per choice. Rows that don't apply are greyed
  (touch size, opacity and vibration while touch controls are Never).
- New settings, each an extra that `GameActivity` turns into an env var or a call:
  - **Resolution** (`render_scale` 50/67/75/85/100 %): the drawable size;
  - **Frame rate counter**;
  - **Screens turn off** (3/10/30 min, Never);
  - **Touch control size, opacity, vibration**;
  - **Battle speed** to start with;
  - **Autosave** every 1/5/10 min or Off (`autosave_minutes`; the old boolean is still read);
  - **Game volume** (20-100 %; `FF6_VOLUME`, applied in the XAudio2 writer).
- **Controller buttons** is its own page (`PAGE_CONTROLS`): one row per game function, showing
  "Y → X" when moved. A opens a "press a button" dialog:
  - it reads only gamepad keys, and a press counts on its release, and only after its own press
    was seen;
  - the D-pad moves between the dialog's buttons, and A on a focused button clicks it rather than
    binding A;
  - a button the game can't use gets a message;
  - the list fallback is still there.
- Ascending orders everywhere, so ▶ always means "more".
- Up/down at either end of the list stays on the page (it used to jump to the command column).

**In-game settings** (`GameMenu`, `GameActivity`):
- A right-side sheet over a scrim, with a "PAUSED" pill. The rows are the settings that can change
  live:
  - battle speed and random battles (the companion's own requests);
  - autosave (`ff6_autosave_minutes`);
  - game volume (`ff6_audio_volume`);
  - frame rate counter;
  - screens turn off;
  - touch controls, size, opacity, vibration (`TouchControls.setStyle`).
- Resolution, aspect ratio and controller buttons need a restart and stay in the launcher; the
  sheet's footer says so.
- **Opening:**
  - Back (a key, or gesture navigation's Back once the bars show), L3 (`padMap.gameButton(code) ==
    BUTTON_THUMBL`, so it follows Controller buttons), or a swipe in from the left or right edge.
  - SDL never sees Back (it would end the game).
  - Not before the cover lifts, and not while leaving.
- **Pause** (`ff6_pause`, `src/hle/ff6_sdl2.c`): the game thread waits in `s_GL_SwapWindow` after
  its frame, with the machine released, so the last frame stays on the screen.
  - The audio writer stops feeding (AAudio `requestPause`, a 20 ms timed wait) until it resumes.
  - The frame counters start over after a pause, so it is not counted as one long frame.
  - `onPause` closes the sheet and resumes first, so Android's own pause path runs as before
    (background autosave).
- **Controller in the sheet:** while it is open, every pad key and stick or hat motion goes to the
  sheet, never to the game:
  - D-pad and stick: move, ◀ ▶ step, with a held stick repeating after 380 ms;
  - A: next value;
  - B or Back: close (or leave the Leave question);
  - Start or L3: close.
  - A and B are the physical A and B here, whatever Controller buttons says.
- **Persisting:** the game runs in the `:game` process, so it can't write the launcher's
  SharedPreferences safely.
  - Each change goes to `files/settings_from_game.properties` (`GameSettings.keepFromGame`, temp
    file and rename, on a single-thread executor).
  - `MainActivity.onResume` merges it (`takeFromGame`) and deletes it.
  - Checked: volume 80 and the counter carried into the next start ("XAudio2: game volume 80%").
- **Leave game** asks first. The note says what will happen, from `ff6_companion_can_save()` (an
  atomic set every frame from `can_save_now()`, also with the companion off):
  - "Your progress is autosaved first.";
  - "The game can't save during a battle / right now: anything since your last save is lost.";
  - "Autosave is off: …".
  - **Stay** is the gold button and has the cursor.
  - Leaving shows "Leaving… Saving your progress". `ff6_leave_save()` makes the next frame write a
    synchronous autosave ("autosave: leaving (play time N s)"); Java polls `nativeLeaveState()`
    for up to 3 s, then `finish()`.
- **First-use hint:** a gold-edged tab at the right edge, "‹ Settings / Swipe in from the edge / or
  press L3", slides in 1.5 s after the cover lifts and nudges once. It goes after about 7 s, and it
  opens the sheet when tapped. Shown until the sheet has been opened once (`ff6game` prefs,
  `menu_used`). The first version was a corner notice; it ran into the game's own top banner.

**Found on the test device.**
- **One swipe did nothing but show the bars.** SDL hides the bars with sticky immersive
  (`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`). With gesture navigation, SystemUI then disables Back
  while the bars are hidden (`QuickStepContract.isBackGestureDisabled`: `NAV_BAR_HIDDEN` without
  `ALLOW_GESTURE_IGNORING_BAR_VISIBILITY`). The first swipe only shows the bars; a second is Back.
  - `BEHAVIOR_DEFAULT` would make one swipe Back, but one swipe up would also go Home. That is
    easy to do by accident with touch controls.
  - So `GameActivity.dispatchTouchEvent` sees the swipe itself: a finger down within 24 dp of a
    side edge that goes 40 dp inward, more across than along. It cancels the touch for the views
    under it, ticks, and toggles the sheet.
  - Once the bars show, SystemUI's Back takes the swipe and cancels ours, and Back arrives as a key.
    Either way one swipe is one toggle (checked: open by right swipe, close by left swipe, one
    "paused" and one "resumed").
- **A light veil over the whole game after closing the sheet with the pad.** `requestFocusFromTouch`
  (the sheet's cursor) leaves touch mode. When the SDL surface took the focus back outside touch
  mode, Android 8+ drew its default focus highlight over the whole view.
  `mSurface.setDefaultFocusHighlightEnabled(false)` in `onCreate`.
- `g_after_pause` was declared after `frame_rate()` used it (the kit build failed once).

**Checked on the test device** (Narshe Mines):
- First-use tab.
- Right-edge swipe opens; left-edge swipe closes; Back key; L3 opens with the cursor on Battle
  speed; B and a scrim tap close.
- D-pad moves through all ten rows (the list scrolls); ▶/◀ change values; a tap on ‹ changes
  volume.
- Live: "XAudio2: game volume 80% / 60% (in-game settings)"; the FPS chip appears; touch controls
  Never → Without a controller → Always appear behind the scrim.
- The game walks again after closing (x 38 → 35).
- Leave game → Stay goes back to Resume. Leave writes an autosave and
  the launcher comes up with the changes merged.
- Not exercised: the "can't save" notes (they need a battle or a scene), the stick's auto-repeat.

## 2026-12-04 M6: sleep audio, live controls and safe exit

- Android screen-power and activity events pause AAudio independently of the settings panel.
  On-device playback state was checked before sleep, during sleep and after wake.
- The in-game settings expose touch layout and vibration, the companion display toggle, and the
  same controller editor as the launcher. Each change applies immediately and persists.
- Startup autoload releases a held button before stopping. The press cap and time limit both
  passed input-sequence checks.
- An unsuccessful or unfinished Leave autosave returns to the game with **Stay** and **Leave
  anyway**. A forced write failure confirmed that the previous save remained intact.

## 2026-12-08 Bug reports: GitHub issue forms, log headers, Report a problem

**Why.** The first four issues had no logs and no version, and half had no device. Issue #1 took
five comments to get them.

**GitHub** (`.github/ISSUE_TEMPLATE/`; live once pushed to `main`):
- `bug_report.yml`, "Report a problem" (label `bug`). Required: What happened?, Device,
  AtmaRecomp version, Game log, Build log. Optional: screenshots or video.
  - The log fields take attachments. A pasted log would pass GitHub's 65,536-character body limit,
    and a `render:` code field can't take files.
  - "No game log" and "Empty" are accepted, because the launcher refuses to save an empty log.
  - It warns that the game log starts over at each game start (`ff6_game_jni.c` opens it with
    `O_TRUNC`).
- `feature_request.yml`, "Suggest an idea" (label `enhancement`): only the idea is required.
- `config.yml`: blank issues off. Links to Known limitations, the latest release, and Atma
  Weapon's Nexus page for problems in the mod's own content that also happen on PC.

**App** (`BugReport.java`, `MainActivity`):
- Every saved log (Download game log, Download build log, Report a problem, and Copy in the build
  log viewer) starts with a header:
  - the app version and package;
  - the model, firmware, Android version and security patch;
  - the chip (`Build.SOC_MANUFACTURER`/`SOC_MODEL`), CPU cores, page size and ABI;
  - the GPU and its GL version;
  - memory and every screen's mode.
  - The GPU comes from a throwaway 1x1 pbuffer EGL context on the IO thread. There is no
    `eglTerminate`: the display is the whole process's.
- **Game Files → Report a problem:** saves both logs, then a dialog lists the saved file names and
  says when the game log was last written ("from your last play, yesterday at 1:28 AM"). Open
  GitHub opens `issues/new?template=bug_report.yml&device=…&version=…`. GitHub fills form fields
  from query parameters named after their `id`. Without a browser, the link is copied.

**Checked on the Thor:**
- The header reads: AYN Thor, firmware Thor_V1.0.0.377, Android 13, QTI QCS8550, Adreno (TM) 740,
  14.9 GB, 1080x1920 and 1080x1240 at 120 Hz.
- The game log (1.9 MB) is far under GitHub's 25 MB attachment limit.
- Firefox opened GitHub's sign-in page, with `return_to` carrying the form link. Back closed its
  tab.
- The test logs were deleted afterwards (the folder did not exist before), and the save was
  restored by sha256.
- The pre-filled form itself can only be seen once the templates are on `main`.

## 2026-12-08 0.1.5: msvcp120.dll / ftgl.dll backup addresses that clear ART's heap (issues #1, #3)

**Symptom.** On a Pixel 5 (#1) and a MediaTek Helio G99 phone (#3) the game exits with code 72:
`msvcp120.dll: its range 0x10000000-0x10071000 is in use (File exists)`. FF6.exe itself loads.

**Cause.** The lifted DLLs hold absolute addresses, so each one only runs where its lift was
compiled. On those devices Android already uses 0x10000000 in the game process, almost certainly
ART's Java heap (the `:game` process is forked from zygote and inherits it).
- The Thor (Android 13, CC collector) has `[anon:dalvik-main space (region space)]` at
  0x12C00000-0x32C00000, ART's usual place, so 0x10000000 just below it is free.
- #1's biggest free block in [0x02000000, 0x80000000) starts exactly at 0x22000000: a 512 MB heap
  from 0x02000000, the start `ff6_jni.c` notes for Android 16. That also covers 0x04000000.
- #3's starts at 0x4A000000.
- ART ships through Google Play system updates, so the layout can change without an Android update.

**Why v0.1.4-NonThorFix did not reach or help them.**
- It was a GitHub prerelease. `releases/latest`, which the in-app update check reads, stayed on
  v0.1.4, and v0.1.4's version pattern doesn't match a `-NonThorFix` tag anyway.
- Its backup addresses (0x04000000, 0x04100000) were tested only on the Thor with the usual range
  blocked on purpose (`FF6_TEST_DLL_CONFLICT=1`). A heap starting at 0x02000000 covers them.

**Change.**
- `tools/prepare_device_kit.py` `DLL_FALLBACKS`: msvcp120 at 0x01E20000-0x01E91000, ftgl at
  0x01EA0000-0x01F1E000. That is the gap between FF6.exe's end (0x01E14000) and 0x02000000.
  - Every device that runs the game already has FF6.exe's range free.
  - The guest heap never goes below `FF6_LAYOUT_MIN` (0x02000000).
  - Nothing else maps there: only FF6.exe, the DLLs and the heap arena are fixed mappings.
- `ff6_reserve_module` now logs the `/proc/self/maps` lines holding a taken range (address, perms,
  name, at most 4), e.g. `[anon:dalvik-main space (region space)]`. The next report names the owner.
- `ff6_module_range()` gives the loaded DLLs' real ranges. `ff6_debug.c` (FF6_FTGL_DEBUG, memfind)
  used to hardcode 0x10000000-0x1017E000, which was wrong at a backup address and also counted
  the unmapped gap 0x10071000-0x10100000 as readable.
- Version 0.1.5 (versionCode 8). Publish it as a full release with a plain `v0.1.5` tag, so v0.1.4
  and NonThorFix installs both get the update prompt.

**Checked on the Thor.**
- First Play after the update: only the two backup lifts were rebuilt (70 s). The build log shows
  `rebased 0x10000000 -> 0x01E20000: 8477 relocations` and `-> 0x01EA0000: 4485`.
- Normal start: both DLLs at 0x10000000 / 0x10100000, first frame.
- With `FF6_TEST_DLL_CONFLICT=1` (env.txt removed as soon as the game process started):
  `using fallback address 0x01E20000` / `0x01EA0000`, both DllMains return 1, and the title
  screen's copyright line (FTGL text) draws.
- The save was restored by sha256 afterwards.
- Still unproven on a device whose ART heap really covers 0x10000000. Ask #1 and #3 for a 0.1.5
  game log.

## 2026-12-08 0.1.6: widescreen side fill, fade cover, music stutter, dash icon, right-edge line, companion colors

Version 0.1.6 (versionCode 9).

**Widescreen 3:2 screens** (`src/hle/ff6_opengl32.c`, `ff6_gl_side_fill`, called from
`s_GL_SwapWindow` before the swap of a shown frame). Menus, battles and the title stay 3:2 and are
not stretched. Their side bars get a blurred, dimmed copy of the picture:
- Copy the 3:2 middle into a texture, halve it 5 times through FBOs, and draw the smallest level
  over the bars (cover mapping, scissored to the bars, at 0.42 brightness).
- Level 0 is `GL_RGB`. The window has no alpha, and gl4es/GLES refuses `glCopyTexSubImage2D` from it
  into RGBA (`GL_INVALID_OPERATION`: the bars stayed black).
- Skipped for frames whose scene took the wide view (field, world map).

**Black 3:2 box in scene changes.** The screen fade (0x0043D2A0, an untextured quad over all of
0..480 x 0..320) can come after the HUD has set the 3:2 viewport again. In a wide frame it then
darkened only the middle. `cover_wide_frame` draws such a quad over the whole window instead (one
color, so nothing stretches). Checked over 800 recorded frames of scene changes: none had a dark
middle with lit sides.

**Music stutter in scene changes and menus** (`src/hle/ff6_xaudio2.c`). The XAudio2 shim feeds
the device from a writer thread and runs the game's voice callbacks on a callback thread. Both need
the guest machine, which the game thread holds through long frames (texture uploads when a scene or
menu loads). `ff6_yield_machine()` lets them in during those frames: from `recomp_yield_hook`,
`fread` and the `glTexImage2D`/`glTexSubImage2D`/`glCompressedTexImage2D` shims. Measured on the Thor:
1 underrun in the opening, none opening menus.

**Auto-Dash icon** (field, bottom right). It now shows only for 5 s after Auto-Dash is turned on
or off (`FF6_DASH_ICON=1` keeps it always on).
- The setting is the byte 0x0132D210. 0x0056BE90 (the icon's tap callback, so also the short B
  press) sets it. 0x0132D20C holds the icon (a cUiFlbFieldDashoes, vtable 0x01288B18).
- The field frame calls 0x0056BF40 (create the icon) and then 0x0056C0A0 (the game's show/hide) at
  0x0082932D. A call-site hook there runs the original, then turns the icon's draw switch off.
- The draw switch is byte +0xF8 of a cUiFlb object: its Draw (0x005AD330, vtable slot 0x24) does
  nothing while it is 0. Only a switch this code turned off is turned back on.
- Not the game's own hide (0x0056BF10): it also turns the icon's input layer off (UI manager
  0x5662C0(4, 0)), and the B press toggles Auto-Dash through that button.
- The first version skipped the icon's FLB sprite draws (0x0055E220) with the icon on the guest
  stack within 64 dwords. That misses the running animation (`NULL_Ico_Dashoes_01`, a nested clip
  that 0x005B6B80 starts while Auto-Dash is on), which is drawn deeper. The old check stays only
  as a fallback.

**The thin line on the right while moving (widescreen field).**
- What it was: a one-pixel column at x 1783/1810/1837/1864 (1080p), one frame in about four while
  walking, more often running.
- Why: `draw_wide_map_tiles` scissors its extra columns to start where the game's 16 columns end,
  x = (margin - offset + 512) * scale, at 150 + (512 - offset) * 3.375 px.
  - For offsets 4, 12, 20 and 28 that edge falls on a pixel center (x.5). GL's fill rule leaves
    that pixel to the right side, but the scissor started at round(x) = the next pixel.
  - So no draw covered that column, and the background showed through.
- Fix: both scissor edges use `pixel_after_edge(x) = ceil(x - 0.5 - 1/512)`. The left edge had the
  mirror case: a one-pixel overlap.
- Checked: an 18 s recording running left and right with Auto-Dash on had no such column on
  either side. The recording before the fix had one in about every fourth frame.

**Companion colors follow Config > Window Pattern** (`"win"` in the snapshot,
`src/host/ff6_companion.c`; `CompanionView.theme()`).
- The 2015 game recolors its window background once, when the menu loads it (0x0056A3xx calls
  0x0056AC20 per pixel, which calls 0x0056A7B0): RGB to HSV, a hue turn, back.
- The table at 0x01254620 (indexed by pattern * 3) gives Patterns 1-5 +0, +60, +140, +110 and
  -90 degrees (blue, purple, red, rose, green). Pattern 6 is -100, gray ((max + min) / 2).
- Values 6-11 (0x005CA460) are the Common_Bg_Wallpaper_a-f pictures. This version's Config offers
  only 1-6.
- Where the value is read, as 0x005CA460 does:
  - In the field and in battle ((0x01CA89B8)+0x4C == 1) it is SNES `$1D4E & 0x1F`.
  - In the menus it is the party object's +0x312 (0x00476040). Config changes it as the player
    picks, and the game fills it from `$1D4E` when a menu opens. Outside the menus it can still
    hold 0: the first version read only this copy and showed blue in the field after loading a
    Pattern 2 save.
- The SNES-era palettes at party +0x31A (8 x 7 BGR555, the save's `$1D57`) are not what this
  version shows (Pattern 2 there is gray).
- The companion turns its window colors the same way (fills, pressed tint, row lines, bar backs,
  backdrop, portrait placeholder, active deck button, notes). Gold frames, text and the map keep
  their colors, as the game's do.
- Checked on the Thor: Patterns 2, 3, 4 and 6 picked in Config. The companion changed with each
  pick while Config was open, kept it after the menu closed, and showed the save's Pattern 2 right
  after loading.

**Tested on the Thor** with the player's save backed up first and restored by sha256 afterwards.

## 2026-12-08 Downloaded Mods: delete from a mod's choices; a clear confirm button

**The choice popup** (`ModChoiceDialog`, opened from any option row, e.g. NPC and other sprites >
Cid):
- Its buttons are real buttons now (`Ff6Menu.style()`): Use selection is the filled gold confirm,
  Cancel the plain navy window. Before, both were gold text, so the confirm did not stand out.
- The choice the game uses now carries a gold "In use" tag in the list, so moving the highlight
  never hides it.
- Downloaded Mods only: a red **Delete** button on the left of the bar, away from Use selection.
  It is grey while Original is highlighted (nothing to delete). It asks first
  (`ModsActivity.deleteChoice`, via `Ff6Menu.showDelete`): the option and choice, the file(s) and
  size, whether that option goes back to the original game, and "Keep" or a red "Delete". A
  controller's focus starts on Keep.
- After a delete the popup stays open with the deleted choice gone and the highlight on what is in
  use. When no choice with files is left, it closes, and the row (and an empty group tab) leaves
  the page. The message under the page says what was deleted.
- Shared files: a choice's file that another choice on the device also needs stays (AWR and NOS
  dialogue portraits share `PortraitsDialogues_Remastered.7z`). When that would leave nothing to
  delete, it goes too, and the question names the other choices that go with it.
- A deleted choice in use sends its option back to the original game (`deselect`). `store()` saves
  the selection without clearing the "is deleted" message; the header Delete mods list uses it too.

**The header's Delete mods button** (red text) opens a new list, `DeleteModsDialog`. The old one
showed only "Cid · NPC and other sprites" and a file name. Its choice name came from the current
selection, so a file not in use could carry another choice's name.
- Every mod file on the device, under the Mods pages' group headers (`ModsActivity.sectionOrder()`),
  each with its count, size and Mark all / Unmark all.
- A row: checkbox, a thumbnail of the mod (the first preview picture, decoded at most 400 px on a
  thread of its own; tap it for full screen), the option ("Cid"), the choice ("Alt Recolor by
  rors"), the file name small, the size and a gold "In use" badge. Music rows show the song and
  arrangement with a note glyph; files with no picture show their extension.
- Naming: a file several choices share says "Needed by NOS, AWR, New, Alternate". An On/Off
  option shows what it does (`ModChoiceDialog.effect`) instead of "On". A file of no option is
  "Added from a mod file".
- Tap rows to mark them: the row turns red and the title line shows "2 to delete · 11 MB of 137
  mods on this device · 640 MB". The red button reads "Delete 2 mods", and Unmark all appears.
  "Mark", not "select", because "selected" already means the mods chosen to play with.
- One confirmation for all of them: each mod by name and size (six, then "…and N more"), the
  total, which options in use go back to the original game, and red Delete / Keep. The list stays
  open afterwards: deleted rows and empty groups leave, and "In use" follows the new selection.
- `ModsActivity.deleteFiles()` deletes, then sends every option whose file in use is gone back to
  the original (after a failure too), and refreshes the page.
- Checked on the Thor: the list, marking and unmarking, and the 2-mod confirmation (Terra in use +
  Sprite set AWR), backed out with Keep. Nothing was deleted.

**Checked on the Thor:** the popup (red Delete, Cancel, gold Use selection, "In use"), and the
confirmation for Cid's Alt Recolor (file, 3.3 kB, "goes back to the original game"). The player
picked up the Thor mid-test and deleted three music tracks with it (one was the old title track
`s001_Grassus_TSSF-SO.7z`, no longer in use). Afterwards Mods/ had 130 files instead of 133, every
selected file was still on the device, no extracted folder was left without its archive, and
there was no crash. Not yet seen on the device: deleting a choice that is in use (the option
should go back to the original) and a shared file (portraits AWR / NOS).

## 2026-12-09 Map research: world map art, the embedded ROM's map data, story switches

Research only, nothing built. For a modern map in the companion: where the player is, and where
the story goes next.

**World map art is in the player's main.obb** (`world/ground/`, read like the portraits):
- `world00_groundRRCC.png` is the World of Balance, `world10_groundRRCC.png` the World of Ruin: a
  16 x 16 grid (RR row, CC column) of 512 x 512 RGBA PNGs, so 8192 x 8192 px per world, 32 px per
  world tile. Same images as `.pvr` (RGBA4444). WoB has 159 tiles and WoR 165; the rest is open sea
  (`world00_water.png` / `world10_water.png`, 128 x 128).
- `world01_*` (13 tiles) and `world11_*` (2 tiles) look like story-change patches. Not checked.
- Towns and castles are not in the ground images: they are sprites drawn on top
  (`world/buildings/town.png`, `Figaro1.png`, `Opera.png`, `Bector.png`, `Waterfall0-3.png`, ...).
- The Serpent Trench is `snake_groundRC.pvr.gz`; not found under `world/ground/`.
- The WoB sea came out red when tiled from `world00_water.png`; the coast tiles' own water is
  blue. Check the water texture against a screenshot before using it.
- Mods that replace these files reach the map too if it reads through the profile overlays.

**`obb/misc/rom.bin` is the Steam build of FF6 Advance** (title `FF6ADVANCE`, code BZ6J, 8 MB,
CRC32 0x479179F5). That is exactly ff6tools' `ff6/ff6j-steam.json` ("Final Fantasy VI Advance 1.0
(Steam)", GPL-3.0 like this project), so its offsets apply as they are. Checked:
- World layouts: `worldLayout1` (WoB) at 0x08605014, `worldLayout2` (WoR) at 0x0860FF44,
  `worldLayout3` (Serpent Trench) at 0x08613205. Each is ff6-lzss (u16 size, then flag bytes LSB
  first; 1 = literal, 0 = 2 bytes: source `a | (b & 7) << 8`, length `(b >> 3) + 3`, in a 2 KB ring
  starting at 0x7DE). It decodes to 65,536 tile IDs (256 x 256).
- World tile properties: 0x08047524, 2 x 256 u16. Bit 4 is impassable on foot, bit 0 impassable on
  a chocobo, bit 1 the airship can't land, bit 5 forest. A breadth-first search over the WoB from
  Narshe (84,33) to Figaro Castle (64,76) on foot found the 64-tile route through the pass.
- Entrances: single-tile entrance triggers at 0x08735A9E (u16 pointers per map, then 6-byte
  records: x, y, u16 map & 0x1FF, flags, xDest, yDest). Map 0 (WoB) has 45 and map 1 (WoR) 35:
  every town and dungeon door on the world map, with its destination map. Drawn on the stitched
  art, each one lands on its town.
- Event triggers at 0x085F5EF0 (u16 pointers, 5-byte records: x, y, 24-bit script). WoB has 9
  (Figaro Castle 64-65,76, Vector 120-121,187, Thamasa 250,128, ...) and WoR 5.
- Also in the definition: map properties (0x086E1880, 432), map layouts (0x08548446), tilesets,
  map graphics and palettes, treasure properties (0x0862B61C: x, y, switch, type, item or GP),
  NPCs, and 414 map names.
- Story switches: `mapSwitches` (768 bits, 403 named, e.g. 1 "Terra Intro Event", 24 "Returner's
  Hideout / Banon joined", 94 "Reached Southern Continent"), `npcSwitches` (1024 bits, 393 named)
  and `treasureSwitches` (512, 283 named). In SNES RAM the map switches start at $1E80
  (switch n = $1E80 + n/8, bit n%8). Check that the port keeps them there.

**Field maps (towns, dungeons):**
- `field/map/mapNNN.bin.gz` (422 maps; 270-820 KB unpacked): RGBA palettes from 0, then an 8-bit
  indexed atlas of the port's own tiles from 0x18000 (256 px wide). It looks like the map layout
  comes from the ROM and these are the tiles drawn for it. Not decoded further.
- `field/screen/mapscreenNNN_L.bmp.gz` exists for only 22 maps (backdrops), so there is no
  pre-rendered map image to reuse.
- Either way works: decode the port's atlas (HD, matches the game), or draw from the ROM's GBA
  tiles (documented, pixel art).

**Not found yet:** the live world map position (the snapshot's x/y come from the field object
table at $0867; on the world map they are "not yet seen"). The world map controller is
0x006DFD00. Find it with a memory diff on the Thor while walking, and the vehicle (foot, chocobo,
airship) the same way.

**Not used:** the pixelguides.org atlas (linked by the player). It is VGMaps' SNES rips, credited
to Reidrex, Osrevad and FlyingArmor, with no license stated, and it has no coordinates. Shipping
it would redistribute art; the player's own files give the 2015 art and the data.

## 2026-12-09 The companion map: live world position, routes and a story guide

Built on the research above. The companion's map tab now shows the world map around the player,
the way to the next story goal, and the towns, exits and chests on the way. Installed on the Thor
as 0.1.6 (code 9); not committed.

**Native (`src/host/ff6_companion.c`, `world_json`):** the snapshot gains `wmap`, `wx`/`wy` (1/16
tiles), `wdir`, `veh`, `air` and `sw`. Found with memory diffs on the Thor while walking:
- On foot and on a chocobo the player stands on whole tiles at `$E0`/`$E2`; the airship flies at
  `$34`/`$38` (1/16 tiles, & 0xFFF). Facing `$F6 & 3`. Vehicle `$11FA & 3`: 0 foot, 2 chocobo, else
  the airship. The parked airship is at `$1F62`/`$1F63`. Checked: wx 2816, wy 1136 is tile 176,71.
- `sw` is `$1E40..$1F5F` as hex: treasure switches from `$1E40`, map switches from `$1E80`
  (offset 0x40), NPC switches from `$1EE0` (offset 0xA0). The port keeps them where the SNES did.
  A character is available when map switch 0x2F0 + actor is set.
- The device kit must be rebuilt for this to reach the Thor: run `python tools/prepare_device_kit.py`
  before `gradlew assembleDebug`. The first test APK lacked it.

**Java, all new except the wiring in CompanionView/CompanionArt/Companion:**
- `MapData`: reads the ROM (the mod's ROM if a profile overlay has one, else `misc/rom.bin.gz`
  from main.obb) with ff6tools' ff6j-steam offsets: world layouts (ff6-lzss), tile properties,
  entrances (with world coordinates for caves that come out elsewhere), treasure, and field map
  layouts for the floor plan (a tile is floor unless its property is 0xFFF7). Caches each plan.
- `WorldArt`: the world map from `world/ground/` through the overlays first (so the
  WORLDMAPTEX_GRAN mod shows), an 8 px/tile overview cached as a JPEG in the app cache
  (`worldmap<W>-v2-<sources>.jpg`), and full-detail cells (LRU, 40 MB) when zoomed in.
  - The sea is picked by color: the game's `world00_water.png` is red and `world10_water.png` blue,
    the world map mod has them the other way round. The bluer one is the World of Balance's.
    "v2" in the cache name drops overviews cached with the wrong sea.
- `StoryGuide`: ordered story steps, each done by a map switch, with a goal map (and a spot on
  the world map). The goal is the first step not done after the last one done; optional steps
  (crossing the Veldt, the WoR's "Look for your friends") can be skipped. The World of Balance has the three scenarios as one
  block (the party's lead goes first); the World of Ruin the sequential steps, then the reunions
  in any order, then Kefka's Tower. Portals the ROM can't give (Figaro Castle's trip, the South
  Figaro cave in the WoB) are listed there.
- `CompanionMap`: the drawing and gestures.
  - World: the overview, detail cells when zoomed in, the trail of tiles walked this session,
    pins for towns, castles, caves and stables with labels that avoid each other and the
    controls, the parked airship, the route and the goal pin, an arrow at the edge when the goal
    is off screen, and the player with a heading cone.
  - Routes: Dijkstra over the 256 x 256 wrapping world (foot: tile property bit 4 clear; chocobo:
    bit 0 clear), cave portals cost 12 steps, then straightened by line of sight. The airship
    gets a straight line (shortest way round the wrap). In towns and dungeons: a breadth-first
    search on the floor plan to the exit toward the goal.
  - Field maps: the floor plan drawn at 12 px/tile; exits (gold toward the goal, green to the
    world, blue doors) with their names; chests gold if closed and gray if opened, tap for the
    contents.
  - Overlays: the title chip (place, vehicle, tile, chests left), locate / + / - / guide buttons
    (the guide can be turned off: pref `map_guide`), the goal card (title, hint, steps and
    direction; tap to show the goal, cycle when there are several), and a card for a tapped spot
    with "Route here".
  - Gestures: pan, pinch, double tap, tap a pin or exit. Panning stops following the player until
    locate is pressed.

**Seen on the Thor:** position and facing right on foot; the goal was "Ride the Phantom Train",
25 steps south, which matches the game's own hint ("Make for the forest to the south"); the route
was drawn; pins named; the mod's world art used. Seen wrong and fixed after: the WoB sea was
maroon (the mod's water names), pin labels could cover the title chip and the buttons, and the
Phantom Train hint said east. The fixes are installed but not yet seen on the device.

**Not done yet:** chocobo and airship routes not checked on the device; the Serpent Trench
(`worldLayout3`) is not drawn; WoR reunion steps checked against switch names only.

## 2026-12-09 Hidden treasure, event items and missable warnings on the companion map

The map now tells hidden treasure from chests, shows items the treasure table doesn't list, and
warns about what can be missed for good. Installed on the Thor (0.1.6/9, 10:46); not committed.

**How the game hides treasure** (`CheckTreasure` in everything8215's ff6 disassembly,
src/field/player.asm): every treasure, chest or not, is in the treasure table. On A, the game
looks at the layer 1 tile under the spot: 0x13 is a closed chest (it becomes 0x12 and plays the
chest sound); anything else is a hidden item and plays the pot sound. `MapData` does the same check
at load (`Chest.hidden`). In the Steam ROM: 312 treasures, 58 of them hidden (Elixirs in
grandfather clocks, tile 0xF8, in Narshe, South Figaro, Mobliz, Nikeah, Kohlingen and Albrook;
pots and barrels in South Figaro, Thamasa and Maranda; bare spots like the Moogle Charm in the
Narshe Mines). pixelguides.org names Arvis's clock Elixir; it matches (map 30, tile 55,30).

**Maps 416-431** (the Advance version's: Dragon's Den, Soul Shrine...) were cut off by
`MapData.MAPS = 416`; it is 432 now, and `CompanionData` reads 432 place names. Their 26 chests
are ordinary ones.

**Event items (`MapExtras`)**: items given by event scripts, found by walking every map's step
triggers, NPCs and startup events (ff6tools' event command lengths, including the variable ones:
`jumpSwitch` 4 + 2 per switch, object scripts 2 + their length byte, `jumpCharacter` 2 + 3n,
`jumpDialog` 1 + 3 per choice). That finds about 60 items, 50 espers and some GP, many of them
story rewards and some misreads, so the list is curated by hand from the scripts and their dialog.
The dialog is in FF6.exe like the item names: records split by `00 C8 B5`, 13 per message
(Japanese first, then English), so dialog n is record 13n + 1 counting from 0x800000.
- Buried in the Cave to the Sealed Gate ("There's something buried here..."), switches 589-592.
- Owzer's Mansion: four chests that are NPCs; each starts a battle first (switches 601-604).
- Choices: Banon's Gauntlet (say yes) or the Genji Glove (say no, then the treasure room soldier;
  either sets 23); Lone Wolf's Gold Hairpin or the moogle (NPC 832); the Ragnarok magicite or
  sword (182); Odin becomes Raiden at the queen's statue (needs 200, sets 733).
- Gifts: the Cursed Shield (184), the Mobliz soldier's Tintinnabulum for Lola's letters (needs
  648, sets 653), Fenrir (needs 657, sets 727), the Zozo magicite, Alexander, Midgardsormr
  (Terrato), Odin, Seraph for sale in Tzen, and the auction house's Golem, Zona Seeker, Hero's
  Ring and Zephyr Cloak (365, 364, 597, 605).
- Event switch n is bit n from $1E80 (NPC switch n is event switch 0x300 + n), so
  `Switches.map(n)` reads both.
- The banquet step's hint now says good answers earn a Tintinnabulum and a perfect dinner a Ward
  Bangle (the script compares the dinner score before each).

**World of Balance only**: maps that only World of Balance entrances lead to (`MapData.worlds`,
through the maps' exits: 49 treasures in 18 maps such as Mt. Kolts, the Returner Hideout, Esper
Mountain, the Imperial Observation Post and the Cave to the Sealed Gate), plus the maps only story
events lead to (`StoryGuide.BALANCE_EVENT_MAPS`: Imperial Camp, Phantom Train, Serpent Trench,
Vector, the burning house, the Floating Continent). Their treasure says "World of Balance only"
while the story is there, and town badges turn orange.

**On the map:**
- Hidden treasure is a gold sparkle (gray once found); chests stay chests. Gifts are a purple box,
  with an orange "!" where taking it loses something else. Taken gifts leave the map.
- A fifth button cycles hidden treasure: shown with what it holds (default), the spots only (no
  spoilers), off. Pref `map_hidden` (2, 1, 0).
- The title line counts "2 chests, 1 hidden left" or "all treasure found".
- World map pins get a badge with the treasure left in that place (`MapData.area`: the maps behind
  its entrance, short of maps another world entrance leads to; a chest two versions of a map
  share counts once). Tapping the pin says how many and whether they're World of Balance only.
- The tap card shows two lines of detail when needed.

**Seen on the Thor:** the fifth button and the corrected Phantom Train hint. The player picked up
the Thor a minute into the test, so the markers, badges and cards are not seen on the device yet.

## 2026-12-09 Game speed on the field and the world map

Players wanted a speed-up outside battles too. It is the battle speed's mechanism with its own
setting (`src/host/ff6_companion.c`).
- **Setting:** `g_game_speed`, 1-4 (`ff6_game_speed`, `ff6_set_game_speed`: 1-4 sets it, 0 steps).
  `FF6_GAME_SPEED` (from the launcher's Settings > Gameplay > Game speed) is the start value.
  Snapshot `"gameSpeed"`; panel `FF6_PANEL_GAME_SPEED` (7); JNI `nativeGameSpeed`.
- **Where it applies** (`ff6_companion_frame`, in order): the loading boost, then the battle speed
  in battle (4x with Auto), then the game speed while a game is played and no menu is open
  (`g_menu_open`: main menu, items, shops, saves stay at 1x so cursors don't race), else 1x.
  The log names the reason: "game speed: 4x", "menu speed: 1x", "battle speed: 2x".
- **"A game is played":** the play clock ($021B-$021E) ran within the last 30 game frames. The
  title doesn't run it, so the title and its menus stay at 1x even with a stale play time after a
  game over.
- **The play clock keeps real time now, at any speed** (`clock_frame`, once per game frame).
  Several routines tick it, one per scene, so it is watched rather than hooked: at s times the
  speed only one tick in s is kept and the clock is written back. The autosave interval reads the
  play clock, so it stays in real minutes too. Before this, battle speed ran the clock 4x. During
  the loading boost nothing is taken back, since the autoload compares the live play time with
  the save's. Measured on the Thor: 32 s of play time in 32 s of wall time, mixing a menu (1x)
  and the field at 2x-4x.
  - **Who ticks the clock:** the field's translated SNES code (`0x0098D530`, called from
    `0x0098BBBC` and `0x0086301C`) reads and writes SNES RAM through accessors (`sub_00439C50`
    reads, `sub_00439D30` writes, addresses `0x0200xxxx` for `$xxxx`), so a search for direct
    writes to 0x014599D7-DA finds only the C++ helper `0x004762D0` (battles and menus, from
    0x0049FF81 and 0x004D9C7D). `0x0200021E` also appears in 0x009A2B82 and `sub_00A81A10`.
  - **First tries:** hooks at the C++ helper's two call sites, then an entry override on it. On
    the Thor the game speed was chosen but never applied on the field, since that helper isn't
    called there. Lifted calls push the return address 0xDEAD0000 (`RECOMP_RETADDR`), so a
    hook can't tell its callers apart from the stack.
- **Sound:** the music is unaffected. The game's mixer fills one XAudio2 source voice from
  `OnBufferEnd`, and the AAudio writer thread pulls at real time (`ff6_xaudio2.c`), so tempo and
  pitch don't follow the frame rate. Sound effects play at normal pitch, but are triggered N times
  as often, like everything else in the scene. Fades that the game steps per frame are faster.
- **Controls:**
  - R3 (`battle_speed_event`, `ff6_sdl2.c`) steps the battle speed in battle and the game speed
    while a game is played (`ff6_companion_playing`); elsewhere it passes through. PadMap names
    the function "Speed".
  - The companion deck's button is "Speed": "Game speed" / "Game N×" out of battle, "Battle
    speed" / "Battle N×" in battle, stepping the one shown. Extras has rows for both.
  - In-game settings: "Game speed" above "Battle speed" (kept for the launcher like the others).
  - The corner notice says "Game speed N×" when it changes.

## 2026-12-09 Companion party with the party split; the name-entry keyboard

**Party split** (Narshe, later the Floating Continent and Kefka's Tower):
- **What was wrong:** the companion's party column showed the first four characters sorted by
  party number, so always party 1. In battle it matched characters by battle slot, but each party
  has its own slots 0-3, so the HP/MP, cards and battle panel could show another party's member.
- **Now:** the snapshot gives each character `"fight"`, its battle slot in the current fight
  (-1 otherwise), from the fight's own list of characters at `$3ED8` (two bytes a slot, actor
  IDs; the translated battle code uses it through the RAM accessors). If none can be read, the
  current party's own slots are used. Battle HP/MP come from that slot.
  `CompanionView.activeParty()`: the fighters in battle, else the current party (`cparty`, $1CF5,
  which the field's party switch updates). The party column, the Party tab and `memberInSlot` use it.
- **Seen on the Thor** (the player's own session at Narshe): three parties; after switching to
  party 3 the column showed Sabin and Gau; in party 3's battle `fight` was Sabin 0, Gau 2, others
  -1, the same as the battle menu's own list (`bm.party` [5,255,11,255]), with live battle HP.

**Name-entry keyboard:**
- Every character's name screen is the same class: start at 0x004D2A51 (init `sub_004D27B0`),
  commit at 0x004D2EA1 (`sub_004D2C00`, hooked by `confirm_name` since 1ed1812), stop at
  0x004D2BAB (cleanup `sub_004D2A80`). The main loop can start text input again (0x0056172B).
- **Why it stayed up after Terra:** SDL's hide is skipped while its window lacks input focus
  (after a tap on the second screen), and it leaves its hidden `DummyEdit` focused, so Android
  showed the keyboard again when the game window regained focus. GameActivity's fallback ran only
  while `mScreenKeyboardShown`, which SDL had already cleared.
- **Now:** every stop sends HIDE_GAME_KEYBOARD. `GameActivity.hideGameKeyboard()` clears the
  field's focus, makes it invisible (SDL makes it visible and focused again on the next start),
  and hides the IME by token and by `WindowInsetsController`. `onWindowFocusChanged(true)` hides it
  again while the game has no text input (`nativeTextInputActive`). Focus moves to the surface only
  when the field held it, so the in-game settings sheet keeps its focus.
- The log says "text input: on (name entry)" / "text input: off" on each change.
- Not yet seen on a later character's name screen (none in the current save).

## 2026-12-09 Load anywhere

The companion's Load (the newest kept state) now works everywhere. Before, it was refused in
battle, and elsewhere it gave up after 3 s ("Return to the field to load a quicksave").

**Two ways in** (`src/host/ff6_companion.c`, `GameActivity.restartInto`, `GameReload`):
- **In place, on the field**, where the game would let the player open its menu (`menu_allowed`:
  no event running, the party standing still), as before: `$59` restarts the field loop into
  Continue mode 9. About 0.1 s.
- **A restart everywhere else.** The game answers the request with `loadError` "restart":
  - at once in a battle, a menu, on the world map (the field loop is not running) or with no game in
    play (the title);
  - on the field after 1 s (a scene, a door).
  GameActivity then ends this game and `GameReload` (an activity in the launcher's process) starts
  it again into the save through the title's Continue, behind the "Loading your save…" cover, at 8×
  and muted. This is the same path as Save States.
- **Measured on the Thor:** about 3.2 s from the tap to the save loaded.
  - The decision takes under 0.15 s, and the old process is gone 30 ms after `GameReload` ends it.
  - The new GameActivity shows 0.8 s later.
  - The autoload takes 1.7 s after the first frame.
  - Left to itself, the old process took 1.9 s to reach its own `onDestroy`, so `GameReload` ends it
    at once. Its settings were written before (the keeper executor), and an autosave replaces its
    file in one step.
- **The restart keeps the session's settings as they are now**, including R3 and companion
  changes: battle and game speed, random battles, autosave, volume, touch controls, FPS counter,
  companion, and controller buttons go into the next intent.
- **The player's quicksave stays in Continue.** The kept state is read from its own file
  (`EXTRA_CONTINUE_FILE` → `FF6_CONTINUE_FILE`, autoload "a"), like the autosave. With no quicksave
  there, it goes into Continue as on the Save States page (`SaveStates.prepareRestart`).
- **With the in-game settings sheet open,** the game is paused and cannot answer, so the restart
  starts at once. A request the game has not answered in 3 s restarts too.
- **The companion's title screen** ("Start or load a game…") has a "Load save state" button, so
  Load works before any game is loaded.

**Bug found on the way: the field reload loaded the wrong save.** Since it was added (2026-12-01),
the in-place reload restored the container's own Continue quicksave, not the chosen kept state.
- **Why:** the scene initializer `sub_00827680` reads the Continue slot twice:
  - at 0x00827CEE, hooked as `CONTINUE_READ`;
  - again at 0x0082812D, when `$0205` (the prompt's answer) is Yes (0), followed by
    `sub_004EF7F0`, which only applies settings from the container.
- `continue_prompt` sets Yes without showing the prompt. The comment there assumed that skipped
  the second read; it doesn't. The second read was not hooked, so it took the live slot, which
  `continue_read` had already put back.
- The 12-04 test could not see this: the kept state had just been made from that same slot.
- **Now:** both call sites go through `continue_read` (`CONTINUE_READ_YES`).
- **Seen on the Thor:**
  - Before the fix, a field Load moved the party from map 20 to map 30 (79, 17) at 6:00:23, the
    player's quicksave.
  - After it, the party stayed on map 20 and the clock went from 21632 back to 21617 (the save's
    21613 plus 4 s).

**Tested on the Thor** (the player's Narshe save, 6:00:13):
- Load at the title (×3), with the new button.
- Load in the opening scene (the player's own test: "a scene" after 1 s).
- Field in place.
- With the game's main menu open ("a menu", 47 ms).
- With the in-game settings sheet open.
Each restart loaded 21613 s at the save's place.

**Not seen yet:**
- **In a battle and on the world map:** the save is in Narshe, which has no random battles. Both
  take the same restart, chosen at once by `in_battle()` or by the map number with the field loop
  not running.
- **The fallback when the container has no valid Continue** (`loadIntoContinue`).

**The game rewrites `userdata/data` on every Continue load.** It changes only the revision and
the CRC; the Continue slot itself is unchanged. During the tests the revision went up by 8.

## 2026-12-09 Language: the game's 12 languages

**The request:** a Settings option for the game's language. FF6.exe carries the text of 12.

**The text** (FF6.exe, SHA-1 235bc6bf...):
- One table, "TXET" at file 0x7D2C1C: 13 languages, 8,838 messages (0x2286), a 6,535,345-byte
  text block from 0x843041 and, between them, 114,948 offsets that do not point straight at
  strings (not decoded; not needed here).
- Every text is 13 records, each starting with U+0235 (C8 B5) and ending with a NUL, so records
  split on `00 C8 B5`. The order: 0 Japanese, 1 English, 2 empty everywhere, 3 German, 4 French,
  5 Italian, 6 Spanish, 7 Simplified Chinese, 8 Traditional Chinese, 9 Korean, 10 Thai,
  11 Russian, 12 Brazilian Portuguese ("tela de título").
- The renderer treats C8B5 as a code (0x005BF24C). Message numbers go through 0x005C5460 (tables
  0x01270A10 and 0x01272F18) to 0..0x2285.
- The mobile version's language picker is in there too ("Select Language", "Play game in
  English?"), with prompts only for the first six languages. Nothing on PC shows it.
- No Windows locale or Steam language call: FF6.exe imports neither GetUserDefault*/GetLocaleInfo
  nor SteamApps.

**What picks the language: `userdata/settings.bin` +0x3C.**
- The file is the 2015 launcher's settings: 16 ints (800, 600, ...), then the input maps (see
  "per-device map" above). Defaults (0x005CBDC0) have +0x3C = 1, English.
- It is read into the settings singleton ([0x01CA962C], made by 0x005CBC60) at 0x00460C4C
  (`sub_005CBB30`) and written back by 0x00460F00 (`sub_005CBCA0`).
- 13 places compare +0x3C with 0 (Japanese) as they draw, e.g. 0x00472324 and 0x00498D6B; the
  title logo is `IMG_Title_JP` or `IMG_Title_US`.
- `0x00549880` hands it out. The text manager (made by 0x005C47D0, [0x01CA88DC]) copies it to
  its +0x28 (handed out by 0x005C5CD0, 17 callers) and to its windows' +0x14, clearing their +0x24:
  the window at +0x38 and those in the vector at +0x1C..+0x20 (0x28-byte entries, the window at
  +8). A window made later takes +0x28 (0x005C4BAB).

**The font has them all.** The game draws its text with `obb/font/Arial-Bold.ttf`, the only font
path in FF6.exe (the other five files in obb/font are unused). Its cmap has 39,262 characters, and
every character in every language's records is among them (checked on the PC against the exe).

**What was built:**
- `src/host/ff6_language.c`:
  - `FF6_LANGUAGE` goes into settings +0x3C right after the settings.bin read (a callsite hook on
    0x00460C4C), before the text manager exists. The game then keeps it in settings.bin.
  - While playing, `FF6_PANEL_LANGUAGE` (8) → `ff6_set_language` → on the next frame, on the game
    thread: settings +0x3C, the text manager's +0x28 and its windows, as 0x005C47D0 does. Text
    the game builds from then on is in the new language.
  - The snapshot has `"lang"`.
- `GameSettings.LANGUAGE`: key "language", default 1 (English), the game's order, each language
  named in itself. Launcher Settings → Language → Game language. The in-game sheet's "Language"
  row sits after Game volume, not first: the sheet opens on its first row, where ◀ ▶ would switch
  the language by accident. The Load restart carries it; Restore default settings resets it.
- Names on the second screen and in the launcher's save lists
  (`CompanionData.load(gameDir, language)`): from the English offsets, a language's record of
  entry n is 13n + language - 1, and Japanese is the record just before English (read from 1 KB
  earlier). An empty name stays English. The companion reads them again when the snapshot's
  `"lang"` changes; the launcher when its cached names are in another language.

**Tested on the Thor** (the player's Narshe save):
- German from the launcher: "language: German (3), settings.bin had another"; the moogle hint
  banner was in German.
- Spanish, the player's own test from the launcher: NPC dialogue in Spanish.

## 2026-12-09 The app's own text in the game's language

**The request:** the launcher, the in-game sheet and the companion follow the Language setting.
Mod names and mod files are never translated. (At first the whole catalog stayed English; later
the same day its sections, generic option titles and presets were translated too, see below.)

**How it works:**
- `Lang.java`: the English text is the key. `Lang.t("...")` looks it up, `Lang.f("...", args)`
  formats with `Locale.ROOT` (positional `%1$s` lets a language reorder), `Lang.mark("...")`
  only marks text kept in static lists, which `Lang.t` translates where it is shown. Never put
  `Lang.t` in a static field: it would freeze the language of the moment the class loaded.
- `Lang.use(ctx, slot)` returns true when the language changed; screens rebuild then. The
  launcher reads the setting each time it comes to the front, so a change made in the in-game
  sheet carries back. The sheet and the companion switch at once (the companion when the sheet
  closes); the companion's map goals are cached per language.
- Missing entries fall back to English. Dates use `Lang.locale()`.
- Files: `android/app/src/main/assets/lang/*.txt` (1,000 keys in 8 files: launcher, launcher2,
  build, files, mods, game, map, guide). An entry is `= English`, then one line per language
  (`ja de fr it es zh-CN zh-TW ko th ru pt-BR`); `\n` is a new line, `\s` a space kept at an end.
- `python tools/lang_check.py` lists missing entries and languages and placeholder mismatches
  (`--todo` the untranslated keys, `--unused` stale entries). It reported 0 of each.
- The same English word can mean two things: the status "Clear" (invisible) and the map's
  clear-route chip clashed, so the chip's key (and its English text) is now "Clear route".
- Official terms come from each language's own game text in FF6.exe: place names (messages
  5048..5121), character names (the default-name table at 0xCFD657, e.g. German "Lock", Chinese
  马修 for Sabin), items and espers, and the menu terms (gil, magicite, espers). Thai keeps the
  English character names, as the game does.
- The Play card's title shrinks (to 60% at most) instead of being cut off ("Wird vorbereitet…"),
  and the card keeps its height.

**Tested on the Thor:** German launcher, Settings, Play (Mods → Build → Start), a real relink
(the built library moved aside: build screen, "FINAL FANTASY VI wird gebaut" and "... ist bereit"
notifications; the rebuilt library had the same SHA-256); the in-game sheet switched live
German → French → Thai → Russian, the leave confirmation, and back in the launcher in Russian;
Save States and loading the autosave in Russian (cover, companion, map guide with the compass);
Portuguese and Japanese switched live while playing (companion and the game's own text); Game
Files, Mod options, Downloaded mods and Delete mods in Japanese with mod names unchanged. No crash
in logcat. The player's saves and settings were restored afterwards.

**The catalog too (released as 0.2.0, versionCode 10):**
- `Lang.catalog(english)` translates a catalog word: a section, an option title that names a part
  of the game (a character, "Battle portraits", "Text font"...), a preset. Its entries are in
  `assets/lang/catalog.txt` (54). A title that is a mod's own name has no entry and stays as
  written. Choice names are mod names: `ModsActivity.choiceName` only translates Default, On, Off
  and No Override (shown as "Original").
- Used on the Mod options pages (section tabs, option rows, presets), the preset picker, Delete
  mods (titles, "Needed by"), and the Play card's "... preset" line.
- `lang_check.py` reads the catalog's words from `atma_options.tsv` (sections, titles) and
  `atma_presets.tsv`; words with an entry are checked like the code's keys, and `--catalog` lists
  the ones shown as written. It reported 1,054 keys, 0 problems, 13 catalog words as written.
- Character and NPC names follow the game's own names (German Kobold for Imp, French Vengeur for
  Interceptor, Japanese 三闘神 for the Warring Triad...).
- Tested on the Thor in Japanese: section tabs, presets (リマスター, クラシック（SNES）) and Party
  sprites (ティナ, ロック... over the mod names as written).

## 2026-12-10 The map leads where the story goes on (0.2.1)

The companion map's suggested path used to lead to a place's world-map entrance, then (inside)
to whichever exit got to that place's entrance map, so it ran to doors, not to the story. Two of
its "done" checks were also wrong: the Kohlingen step waited for a switch set only by an optional
scene, so the guide stayed on Kohlingen through Zozo, and the Opera step used switch 270 ("Named
Setzer"), which is set in Owzer's house *before* the opera, so the guide jumped to "Fly to
Vector". Treasure was never a route target and still isn't (chests and hidden items are markers
only).

**Where each step's story goes on.** `StoryGuide.Step.in(room, x, y)`: the field map and the
trigger or NPC that sets the step's done switch, found by walking the ROM's event scripts
(ff6tools `ff6j-steam.json`: event triggers at 0x085F5EF0, NPCs at 0x0871D34C, startup events at
0x08710B90, scripts in 0x087A0000..0x087E8B95; opcodes D0..DD set/clear switch
`(op-0xD0)/2*256 + arg`, even = on; C0..CF, B2/B3, B6, BE, BD, B7 followed). `Goal` carries
`story, sx, sy` and `aboard` (the step is done on the airship: the world map leads to where it's
parked). Fixed done switches: "Follow Terra west" = 268 (Figaro Castle moved west, set by the NPC
at map 61 6,33), then "Search Zozo" (84, room 226); Opera = 367 "Learned Airship Controls" (set on
the Blackjack's deck, map 6), led to the impresario at 237 (60,48); "Fly to the Southern
Continent" = 94 below deck (map 7, 12,8). The parked airship shows only once 367 is set. Terra's
scenario is 32 (the way into Narshe at map 20 15,57) then 33 (the elder, map 30 66,35); Locke's
ends at 30 (its old step on 32 was Terra's). New "Rest in Thamasa" (142, the inn); the World of
Ruin's thieves are 171 (café) then 172 (their ship).

**Rooms, not maps.** `MapData.Plan.areas()` numbers the walkable areas of a field map (a town map
holds its houses as separate areas); diagonal stairs join tiles (tile property 0x40 up-right,
0x80 up-left), or Zozo falls apart into islands. `exitToward(from, x, y, target, tx, ty)` searches
rooms (map, area) breadth-first from the player's room, arriving in the area at each exit's
destination tile, until it reaches the goal room (the area holding tx, ty), stopping at world
exits. `CompanionMap.way()` runs it on the router thread (it decompresses each map's layout once)
and falls back to: in the goal's place already but no exit leads on (only a scene does: the
Sealed Gate's cave, the burning house, the Phantom Train) → "Here · Keep exploring" with no exit
lit; else the place's entrance map; else out to the world map. In the goal room, the route walks
to the spot (or a tile beside it, as an NPC stands on it) with a goal pin; within a tile it says
"Here · You've arrived".

**Checked:** the Java search against the Python model for 30 story steps (all reachable rooms
routed, the scene-only ones "keep exploring"); the new step order against the player's own saves
(castle trip at 6:19 → Zozo, Zozo done at 7:20 → Opera, Setzer named at 7:28 → still Opera); and
on the Thor in the player's autosave (Owzer's Mansion, 7:31): "Find Setzer at the Opera House",
"★ Jidoor" exit lit, 5 steps south. Saves and prefs restored by checksum afterwards. 14 new
strings in 11 languages (`lang_check`: 1,058 keys, 0 problems). Version 0.2.1 (versionCode 11),
a patch: it fixes the guide. Released as `build/release/0.2.1/AtmaRecomp-0.2.1.apk`.

## 2026-12-15 0.4.1: the SDL USB permission fix, released

`patches/SDL2/0001-scope-android-usb-permission-receiver.patch` (commit 3f34569, applied by
`tools/setup.ps1`) registers SDL's USB permission callback separately, `RECEIVER_NOT_EXPORTED` on
API 33+, keeping the system attach/detach broadcasts on the plain registration. The Thor had been
running a 0.4.0 build with this fix while the published 0.4.0 was built before it; both said
0.4.0/13, so the update check could never offer the fix. 0.4.1 (versionCode 14) is a patch
release carrying only it: `build/release/0.4.1/AtmaRecomp-0.4.1.apk`, installed on the Thor.
Builds are `gradlew assembleRelease -PatmaApplicationId=com.ff6recomp.atmatest` (the release
type is signed with the debug key, so it updates the same installation).

## 2026-12-15 Side by side sizes the game first (issue #10)

FF7Recomp's "Side by side (wide screens)" (`GameActivity.AspectFrame`) makes the game as tall as
the window at its own aspect, up to 75% of the width, and gives the panels what is left. Ours
sized the companion first (a third of the width, at least 260 dp), so a 21:9 phone shrank a 16:9
picture to 1600×900. `PlayArea.panelWidth` now defaults to the width a full-height picture leaves
(`w - h / aspect.height * aspect.width`), still clamped to at least a quarter of the width or
220 dp and leaving the game 360 dp; a dragged width wins, and the drag snaps to the new default.
The launcher's Resolution row uses the same `viewport`.

**Checked on the Thor:** 1920×1080 Widescreen: companion 507 px, picture 1408×792 (was 1280×720);
the top screen set to 2414×1080 at 420 dpi (the issue's phone): Widescreen 605 px and 1808×1017
(was 1600×900), Original 794 px and 1620×1080. Hide, show, drag and the snap back all work. Size,
density, volume and the player's Landscape/Widescreen settings restored afterwards.

## 2026-12-15 Recents showed static: frames of a suspended game are not presented

**Seen:** a swipe up from the bottom (Recents, `ACTION_TOGGLE_RECENTS`) showed the game's live card
as TV static, flickering. The activity stays resumed there; only the window's focus goes.
- **Why:** on `SDL_WINDOWEVENT_FOCUS_LOST` FF6 suspends (`[guest] system suspended`, its
  SoundSystem) but keeps swapping: in turn a frame with no GL call at all and one with calls but no
  picture. With EGL's undefined back buffers those frames put garbage on screen, and the widescreen
  side fill blurred it grey. In 2,049 focused frames there was not one empty frame.
- **Now** (`src/hle/ff6_sdl2.c`, `skip_unpresentable_frame`): from FOCUS_LOST until FOCUS_GAINED
  (`track_focus`, in `s_PollEvent`), and for any frame with nothing drawn (`ff6_gl_frame_drawn`,
  set by the clear and draw shims in `ff6_opengl32.c`), the swap is skipped, so the card keeps the
  last picture. The loop is kept to the frames it would have shown; the frame statistics skip the
  gap. Log: "window not focused (game suspended)…" and "presenting again after N s…".
- **Checked on the Thor:** title and field (the player's autosave on the Blackjack): the card's
  adjacent-pixel difference went from about 159 (static) to a normal picture's 1-11; back in the
  game the field's timer kept counting. The player's autosave unchanged (md5).

## 2026-12-15 Cheats: Abilities (all Lores, Rages, spells, per character)

**Asked for** (a player's request): all of Strago's Lores and Gau's Rages from the start. It was widened
to every set a character otherwise learns during the story, chosen per character.

**Where the port keeps abilities.** Found in the player's own saves (read-only copies of
`states/autosave.ff6slot` and `game/userdata/data`) and in the lifted battle code:
- **A Continue slot** (0x6410 bytes; the autosave has the same layout) is a 16-byte header, then
  SNES RAM `$1600-$1FFF` from offset 0x10. At +0xA10 are the esper bits, at +0xA20 the 288 item IDs,
  and at +0xB40 their counts. The container's regular slots use a smaller layout.
- **Spells are not at the SNES `$1A6E`** (zero in every save). They are at `$1869 + 64 × character`:
  the SNES inventory's old place, now free because the port keeps its items elsewhere.
  - Each row holds 54 bytes in the SNES spell order; 0xFF means learned.
  - Proof from the saves: Terra (Lv 13) has 0, 4, 45 and 50 (Fire, Drain, Cure, Antidote), and Celes
    (Lv 17), at `$1869 + 6 × 64`, has 1, 35, 45 and 50 (Ice, Imp, Cure, Antidote). Both are exactly
    their natural magic, and nobody else has any (no esper has been equipped yet).
  - The battle code agrees: 0x00AE33AD-0x00AE3421 multiplies the character by 0x40 through the
    emulated multiplier and adds `$1869`. The text table at 0xC9D3C1 has the spell names at entries
    279-332, in the same order.
- **Espers are not at `$1A69`**: that address is Relm's spell row (`$1869 + 8 × 64`). They are
  the 16 bytes before the live item IDs (0x014927BC). The saves have `09 01 02 00` there: bits 0, 3,
  8 and 17 = Ramuh, Siren, Stray/Cait Sith and Kirin, the set Zozo gives. The companion's
  Player info read `$1A69` and would have counted Relm's spells as espers. It reads 0x014927BC now.
- **Skills** stay where the SNES game had them and the saves agree: Bushido `$1CF7` (0x0F for Cyan
  Lv 16 = 4 techs), Blitzes `$1D28` (0x0F, Sabin Lv 17), Lores `$1D29-$1D2B` (the 3 starting
  ones), Rages `$1D2C-$1D4B` (9) and Dances `$1D4C` (1).
- **Rage n is monster n.** Monster 255 is Tonberries (the SNES Pugs), outside the 255-entry list.
  Siegfried (55) and Typhon (64) never appear on the Veldt, so "all" sets the other 253 bits.

**What it does** (`ff6_cheats.c`; one more word per character in `cheats.json` and in JNI):
- **Bits:** 1 = all 54 spells (Terra to Gau), 2 = the character's own set (Cyan, Sabin, Strago,
  Mog, Gau).
- **When it applies:** on every safe frame (when the game would allow a save) while cheats are on,
  learned bits and bytes are set and never cleared. Spells go only to a row whose record is that
  character, not to a stand-in such as Narshe's moogles in Strago's and Relm's slots. Skills are
  set before the character joins.
- **Saved files:** a `cheats.json` from before this change (90 numbers) loads with no abilities
  on.
- **The editor:** **Abilities** has Skills first, then Magic per character, each with a progress
  line from the companion's counters. The snapshot now also sends `counters.magic`: learned spells
  per character. **Turn all on** / **Turn all off** stay in the dialog. Labels reuse the companion's
  translated "Lores (Strago)" etc.; the new strings are in `cheats.txt` in 12 languages.

**Left out:**
- Terra's Morph, which the Zozo scene gives (her commands already list it).
- Edgar's Tools, which are items.
- Gogo, who copies the others' commands.
- Espers, which no character owns.

**Seen, not fixed:** `CompanionData.esper()` names esper n from text entry 336 + n. But 336 is
Siren (esper 3), and Ramuh, Ifrit and Shiva have no entries there: 333-335 read Flood, Gravija
and Valor. An equipped esper's name on the companion is probably wrong. To be checked with a save
that has espers equipped.

**Checked on the Thor** (APK sha256 9f742977..., 0.4.1/14):
- **The game (autosave, on the Blackjack):**
  - The log showed "character 1 learned 54 spells", "all Lores learned" and "all Rages learned"
    right after the load.
  - The in-game Abilities screen showed Lores 24 of 24, Rages 253 of 253, Locke 54 of 54, Terra
    4 of 54, Bushido 4 of 8, Blitzes 4 of 8 and Dances 1 of 8.
  - FF6's own Abilities menu listed Locke's white magic, Cure to Reraise. Gau was KO in this
    save, so his Rage list could not be opened.
- **The launcher:** the dialog shows "24 in all"-style totals, and the main row shows "3 on ›".
  Turn all on, then Turn all off, both worked.
- **The player's data:** the app was force-stopped so nothing was saved. The autosave md5 (1c69fd...)
  is unchanged. The container differs only in its startup header bytes (0x44 and 0x60-0x63). Cheats
  are back to Off with nothing on. `lang_check`: 1103 keys, 0 problems.
- **Testing method:** adb's `input keyevent` does not reach the game as a controller. `sendevent`
  on `/dev/input/event9` (the built-in pad, "Xbox Wireless Controller") does: 304 A, 305 B, 308 Y
  (FF6's menu), 544-547 for the D-pad.

## 2026-12-15 0.4.2, released

versionCode 15. Carries everything since 0.4.1:
- e76f625: Side by side sizes the game first (#10).
- 33c42e8: the Recents (Switch Apps) static fix.
- 9d05c37: Swap screens (#9).
- ac48173: Cheats → Abilities.

The user asked for 0.4.2. By the rule in "The app's own text in the game's language", new features
would make this a MINOR release (0.5.0). The APK is in `build/release/0.4.2/AtmaRecomp-0.4.2.apk`
and installed on the Thor.

## 2026-12-15 Update now: the app installs its own updates

First item of the 0.5.0 plan (quick wins). Before, "Update available" only opened the release page.

- **How:** `AppUpdate` now also reads the release's APK asset: URL, size and GitHub's `digest`
  (`sha256:…`). `AppInstaller` streams the download straight into a `PackageInstaller` session
  (`setAppPackageName` so a different app ID fails instead of installing a second app), hashes it
  on the way, and commits only when size and SHA-256 match. No copy of the APK is kept on the
  device, and a session left by an interrupted download is abandoned on the next try.
- **The answer** comes back to a `RECEIVER_NOT_EXPORTED` receiver in `MainActivity`
  (`updateAnswer`): STATUS_PENDING_USER_ACTION starts Android's prompt, SUCCESS ends the process
  as the app is replaced, ABORTED shows "Update canceled.", CONFLICT/INCOMPATIBLE (signed
  differently) and STORAGE get their own messages. Some Android versions send nothing when the
  prompt is canceled, so returning to the launcher after the prompt also ends the update state.
- **Manifest:** `REQUEST_INSTALL_PACKAGES`. The dialog says Android asks once to allow
  AtmaRecomp to install apps (only while `canRequestPackageInstalls()` is false), and warns when
  the game's process is still open in the background.
- **The dialog:** Update now / Later / What's new (stays open while the release page is viewed).
  The download dialog has a bar, "x MB of y MB" and Cancel, and keeps the screen on.
  19 new strings in 12 languages; `lang_check`: 1122 keys, 0 problems.
- **Tested on the Thor** with this build labeled 0.4.1 (versionCode 15), so it offered the real
  v0.4.2: download with progress, checksum passed, Android's "unknown apps" screen, then
  "Do you want to update this app?" → Update. The installed APK's SHA-256 was the release's
  (574788da…), with the launcher's data intact. Cancel during the download: "Update canceled.",
  no session left (`dumpsys package` shows no active install sessions). Afterwards the normal build
  was installed again and the app's install permission was set back to default.
- **Test note:** after "Allow from this source" is turned on, Android returns to its prompt by
  itself; an extra Back there cancels the install (INSTALL_FAILED_ABORTED).

## 2026-12-15 Report a problem: one zip

Second item of the 0.5.0 plan. Before, Report a problem saved the game and build logs as two
files and the form asked for both.

- **`ReportZip.save`** writes `AtmaRecomp report <date time>.zip` to Download/AtmaRecomp through
  MediaStore (IS_PENDING while written, deleted on failure). Inside:
  - `report.txt`: BugReport's header, free space, the `ff6recomp`, `ff6game` and `ff6companion`
    preferences (keys that look private, matching steam/token/pass/secret/account/login/cookie/
    guard/user, are written as "(left out)"; Steam keeps no sign-in today anyway),
    `settings_from_game.properties`, `cheats.json`, `selection.txt`, the Mods/ and Patches/ file
    lists with sizes, and up to 16 `ApplicationExitInfo` records (Android 11+: time, process,
    reason, status, importance, PSS/RSS, description).
  - every non-empty file in `logs/`, each under BugReport's header; a log over 8 MB keeps its end.
  - `exits/…-anr.txt` and `exits/…-tombstone.pb` from `getTraceInputStream()` for ANRs and native
    crashes (up to 4 MB each; tombstones are Android's protobuf).
  - No saves, game files or mods themselves.
- **The dialog** names the file, says what is inside and how old the game log is, and has
  Open GitHub / Share / Cancel. Share (ACTION_SEND with the MediaStore Uri and a read grant)
  keeps the dialog open. If saving fails, the dialog still offers the form.
- **The GitHub form** (`bug_report.yml`) now has one required "Report file" box instead of the
  game log and build log boxes, with a note for 0.4.2 and older.
- Strings: 7 new and 4 retired; `lang_check`: 1125 keys, 0 problems.
- **Tested on the Thor:** the zip (9.5 KB: report.txt 11.6 KB, game.log 39 KB, build.log) had
  the settings, the 131-file selection, the mod list and 16 exit records, including this
  session's updates ("installPackageLI") and a SIGKILL of :game at 10:44. Share opened Android's
  chooser with the file's name, and Back returned to the dialog. The test zip was deleted from
  Download afterwards.

## 2026-12-15 Booster icons

Third item of the 0.5.0 plan. The corner notice names a speed change for 1.6 s; nothing said
afterwards that the game was still at 3× or had no random battles.

- **`BoosterIcons`** (a row of chips in `GameActivity`'s top corner, under the FPS counter):
  game speed > 1 (fast-forward + "2×"), battle speed > 1 (crossed swords + "3×"), random battles
  not Normal (a "!" in a circle, crossed out for None, "½", "2×"), cheats on (a star). The icons
  are drawn with Canvas paths, not emoji (emoji glyphs differ per device and may be colored);
  each chip's content description names it in words.
- **Updates** come from `watchNotices` every 250 ms (`nativeGameSpeed`, `nativeBattleSpeed`,
  `nativeEncounterRate`, `cheatsEnabled`), so R3, the companion's buttons and the settings sheet
  all show at once. `placeNotice` stacks FPS counter → icons → notice; the companion-slot shift
  moves the icons with the others.
- **Setting** `booster_icons` (boolean, default on): launcher Settings → Display and the in-game
  sheet ("Booster icons", after Frame rate counter); kept through settings_from_game like
  show_fps, cleared by Restore default settings. 2 new strings in 12 languages; `lang_check`:
  1127 keys, 0 problems.
- **Tested on the Thor** at the title screen (no save loaded): with game speed 2×, battle speed
  3× and random battles None from the sheet, the three chips showed at the top right. Setting
  game speed back to 1× removed its chip at once, and the "Game speed 1×" notice appeared under
  the chips. Booster icons Off hid them with the boosters still on. Everything was set back
  (1×, 1×, Normal, On) and the game force-stopped. The autosave was unchanged; the game's launch
  rewrite of userdata/data and userdata/cloud/data was undone (both back to cc3fb0e4…).

## 2026-12-15 Cutscene dim

Fourth item of the 0.5.0 plan, after FF7Recomp's companion, which dims while a scene plays so the
second screen does not pull the eye from the story.

- **Native signal** `"scene"` in the companion JSON (`ff6_companion.c`, `scene_running()`): the
  party is loaded, no battle, no main menu, no continue prompt, and the field/world "menu OK"
  hooks (`menu_ok_field` 0x0082931E, `menu_ok_world` 0x006E07D8, which set `g_menu_ok_at`) have
  not fired for 120 presented frames × game speed. Those hooks run every frame the player could
  open the menu, i.e. has control; events, dialogue and scripted walks stop them. `g_frames`
  counts presented frames, so a paused game (settings sheet, companion editor) never looks like
  a scene. Battles are left out: the companion's battle page is live input.
- **`CompanionView`**: `updateDim()` runs on the 100 ms poll and fades an overlay (drawn after
  the children in `draw()`) to 65% black over 600 ms, or back over 250 ms. A touch keeps it bright
  for 10 s (`awakeUntil`); while dimmed, the whole first gesture is swallowed so a wake tap never
  presses a button. Open editors (cheats, picker) are never dimmed.
- **Setting** `companion_dim` (boolean, default on): launcher Settings → Second screen and the
  in-game sheet ("Dim during cutscenes", after Companion screen), kept through
  settings_from_game, cleared by Restore default settings. 2 new strings in 12 languages;
  `lang_check`: 1129 keys, 0 problems.
- **Tested on the Thor** with Game layout set to Side by side · right for the test (the AYN
  overlay blacks out the bottom screen in captures). The title's credits march counts as a
  battle and stayed bright; the title with no party stayed bright. With the Blackjack save
  state loaded, the panel stayed bright under control past the 10 s wake window. Talking to
  Setzer had dimmed it by the 4 s capture, and it stayed dim through the following scene; a tap woke it
  without selecting the Party tab under the finger, and it dimmed again 10 s later. Loading the
  state again brought control back and the panel brightened. With the setting Off, the same
  dialogue left it bright. Settings were set back (Dim On, Landscape), the game force-stopped,
  and the state load's rewrite of userdata/data and userdata/cloud/data was undone (both back
  to cc3fb0e4…; autosave and settings.bin unchanged).

## 2026-12-16 SD card storage (research spike)

Fifth item of the 0.5.0 plan: can the big files live on an SD card, and what would it take?
Research only; no code changed.

**What AtmaRecomp keeps where (the Thor, with the user's mod set):**
- `Android/data/<pkg>/files/game`: 747 MB (main.obb 739 MB, FF6.exe 17.6 MB) plus the game's own
  saves in `game/userdata`. A folder picked with the system picker and All files access works
  too, but only in internal storage: `MainActivity.treeToPath` returns null for any volume but
  `primary:`, so an SD folder gets "Choose the game folder in internal storage".
- `files/atma/Mods` + `Patches`: 611 MB of downloaded .7z files.
- `files/atma/cache`: each selected archive extracted into its own folder (131 here) plus
  `_rom`; the shell cannot read their size (the folders are mode 2700).
- `files/states`: 5.7 MB of save states; `files/logs` 44 KB.
- Internal app data (`files/device-build`, the compiled game) plus `atma/cache`: about 1.9 GB
  together (StorageStats data 3.31 GB minus the 1.37 GB measured above).

**The SD card on the Thor:** a portable volume (`public:179,1`, id 6534-3931), exFAT, mounted
`noexec,dirsync`, reached through FUSE at `/storage/6534-3931`. Adoptable storage is not offered.
- Reads are fine: 86 MB/s sequential (600 MB of an existing file, cold), and 200 random 64 KB
  reads took the same time as on internal storage (the cost was dd's process start).
- Writes are slow: FF7Recomp measured 8 MB/s and 18 ms per new file through FUSE to a card on
  the Thor, against 700 MB/s and 0.2 ms internal (their GitHub #136). Not re-measured here, to
  keep test files off the user's card.
- `noexec` does not matter for the game files: the engine reads FF6.exe and main.obb with plain
  file I/O into anonymous mappings (`ff6_boot.c`, `ff6_modules.c`). Code can never run from the
  card, so `device-build` stays internal.

**How FF7Recomp does it** (`Storage.java`, bhuiyah/ff7-recomp-android 1ab16a5): Settings >
Storage with three places: the app's internal folder, the app's own folder on the card
(`getExternalFilesDirs(null)[1]`, no permission needed, removed on uninstall), or a custom folder
anywhere (All files access). A separate mods folder can be chosen too. A move copies everything
with progress, checks free space first, and deletes the source only after the whole copy
succeeded. Before moving, `probe()` writes, reads back and deletes a 4 MB file (GitHub #120: a
Retroid Pocket 4 Pro card took the move, then failed every later write with EPERM). The launcher
says so when the card is missing. The mod cache (unpacked files, written during play) stays
internal when the files are on a card, under a 2 GB limit (#136). The native side gets the
paths through environment variables.

**What it would take here:**
- **A, SD folder through the picker (about half a day):** `treeToPath` maps any
  `com.android.externalstorage.documents` volume to `/storage/<id>/...` (FF7Recomp's version).
  Needs All files access, as picked folders already do. Moves only the game (747 MB) and its
  saves; the player copies the files themselves.
- **B, Settings → Storage: Internal or SD card (about 2 days):** the managed `game` folder and
  `atma/Mods` + `Patches` move to the app's folder on the card, with no permission. Includes the
  copy-then-delete move with progress, the space check and write probe, the card-missing message
  at Play, and Report-zip lines. `atma/cache`, `device-build`, `states` and logs stay internal,
  because they are written during play or must be executable. Frees about 1.36 GB with this mod
  set; the internal floor stays about 2 GB.
- **C, FF7Recomp parity (B + custom folder anywhere + separate mods folder, about 1 more day):**
  mostly useful for backups and sync, which nobody has asked for yet.

Risks either way: the card can be removed while the game runs (game saves in `game/userdata`
would then fail to write); some cards misbehave (#120), hence the probe; Steam downloads and mod
downloads to the card run at card write speed.

## 2026-12-16 Settings → Storage: Default or a folder you choose

Built first as option B of the research above (internal storage or the app's folder on the
card), then changed on request to two choices: **Default** (the app's own external files folder
in internal storage) or **Choose a folder** anywhere on the device or its SD card. The chosen
folder is the "public folder" route of the research: plain file paths with "All files access".

- **`Storage`**: `root()` is the chosen folder (the `ff6recomp` pref `storage_custom`), else the
  app's own folder. `missing()` is true when the chosen folder can't be reached (card out, or
  "All files access" withdrawn); `root()` still answers the chosen folder so nothing is written
  elsewhere, and the game check says what is wrong. `gameDir()` (the managed `game/`, with the
  game's saves) and `modsHome()` (`atma/Mods`, `atma/Patches`) live under the root.
  `ModsPrep.root()` (cache, selection, profile, URLs.ini) stays internal; `modsDir`/`patchesDir`
  follow `modsHome()`. A folder picked in Game Files never moves.
- **Choosing a folder**: without "All files access" the launcher explains it and opens the
  setting, then continues with the picker. `ACTION_OPEN_DOCUMENT_TREE`'s tree URI is turned into
  a path (`primary` → `Environment.getExternalStorageDirectory()`, else `/storage/<volume>`).
  Refused: the app's own folders (internal or card: "choose Default instead"), a folder inside
  or around the current one, and the top of a volume. A folder that already holds `game/FF6.exe`
  or `atma/Mods` is offered as "Use these files" (no copy, e.g. after a reinstall); any other
  folder must be empty (hidden files allowed). A `.nomedia` keeps the game's images out of
  the gallery.
- **`Storage.move`**: write probe (4 MB written, read back, deleted), free-space check (size +
  64 MB), clears what an earlier move left at the destination, copies with fsync and length check
  and keeps the modified time (the extracted mods' "unchanged" stamp is size + mtime, so nothing
  is extracted again), remembers the place, then deletes the originals and an empty `atma/`.
  A failure or Cancel deletes the partial copy. The patched ROM's cache key holds the obb's path,
  so it is patched again once after a move (a second or two).
- **Launcher**: Settings → Storage → Game files and mods (the value is "Default" or the folder's
  name, with ⚠ while it can't be reached), a confirmation naming the size, a progress dialog with
  Cancel (screen kept on), and `busy()` while moving. Refused while the game process is alive.
  With the chosen folder unreachable, Default offers "Use the default folder" without moving.
  Steam downloads, Repair, the mods size and the first-run check use the new paths. The report
  zip names the place, the folder, whether it can be reached and "All files access".
- Strings in 12 languages (1170 keys, 0 problems).
- **Tested on the Thor** with the user's 1.3 GB (game + 131 mod archives). SD card build: Cancel
  at 53% left no copy and all 152 files unchanged by md5; the move to the card took about 50 s
  (the 739 MB obb at ~90 MB/s); all 152 files matched with their dates; the game played from
  `/storage/6534-3931/...` (the 5 exe patches from there, the 125 overlays from the internal cache
  with no re-extraction). Chosen-folder build: the picker's grant, a move to
  `Internal storage/AtmaRecompTest` (152 files matched by md5), play from there (game folder,
  userdata and exe patches from the chosen folder, title screen reached), and the move back to
  Default (all files matched except userdata/data and cloud/data, rewritten by the launch and
  restored from the backup, cc3fb0e4…). Not tested: taking the card out, or withdrawing "All
  files access" (both would affect the user's other apps).

## 2026-12-16 0.5.0, released

versionCode 16. The "quick wins" release, everything since 0.4.2:
- 5066c79: Update now (the app downloads and installs its own updates).
- 6f61d02: Report a problem saves one zip with logs, settings and crash records.
- f5c48b2: Booster icons for active speed, random battle and cheat boosters.
- 2e756bb: Cutscene dim (the companion dims while a scene plays).
- Settings → Storage: Default or a folder you choose (above).

A MINOR release, since it adds features. The APK is in `build/release/0.5.0/AtmaRecomp-0.5.0.apk`
and installed on the Thor.

## 2026-12-18 0.5.1, released: security (issue #12 and a review)

Issue #12 said the APK is signed with "a key everyone has". It was signed with the debug key, but
with this PC's own `debug.keystore` (generated here 2026-10-23, never committed or shared), so the
claim was overstated. The real weaknesses were the public default password `android`, no backup,
and the same certificate on every debug app built on this PC. A review of the whole app found a
more serious path: mods could become native code.

- **Release key with rotation.** `%USERPROFILE%\.atmarecomp-signing` (ACL: this user only):
  `atmarecomp-release.p12` (RSA 4096, PKCS12, alias `atmarecomp`, certificate SHA-256
  36ea8a15…1a085), `release.pass.dpapi` (a random password, DPAPI-encrypted for this Windows
  account; it is never printed) and `lineage-debug-to-release.bin` (`apksigner rotate`: the debug
  key keeps only installed-data; no shared-uid, permission, auth or rollback).
  `tools/sign_release.ps1` runs after `assembleRelease` (Gradle `signReleaseApk`): v3 only, with
  `--rotation-min-sdk-version 28` (without it apksigner rotates only in the v3.1 block, Android 13+;
  a v2 block must be signed by the oldest signer, the debug key, so none is written: minSdk 29
  verifies v3), checks the certificate and deletes the APK on any failure.
  `-PatmaDebugSignedRelease` skips it for local tests only.
- **Code patches.** Any `.ips`/`.dif` for FF6.exe that writes `.text` was lifted into the game
  (`build_on_device.py patch_variants`). Now only Atma Weapon's three code patches are lifted:
  `ALLOWED_CODE_WRITES` holds the SHA-256 of their code writes (Defilter.dif 77 runs,
  DEFILTER_SANEUI.dif 51, AUTORUNSPRINTSHOES.dif 2); Opera_Timing, FPS60CHOCOBOAIRSHIP and
  CELESRESTO_FF6.exe.ips write data only. Earlier variants in `variants/` are filtered the same way.
  The launcher refuses a patch that touches an executable section unless its file SHA-256 is one
  of the three (`ModIntegrity.verifiedPatch`), and the profile names a private copy in
  `files/verified-patches/`, so a file in a shared folder can't be swapped after the check. All
  six catalog patches were compared with the Thor's copies: identical.
- **Recorded hashes.** `ModIntegrity` records each mod file's SHA-256 when it is downloaded or
  imported (`files/mod-sha256.properties`) and checks it before an archive is extracted, before
  the ROM is patched and for every exe patch. A file without a record (older installs, a folder
  adopted with "Use these files", whose records are reset) is recorded on first use.
- **Confined game paths.** `hle_host_path` (src/host/ff6_paths.c) refuses a guest path outside the
  game folder (absolute, or climbing out with `..`); it becomes `/dev/null/ff6-path-refused`. The
  game only uses relative paths (win32hle reports C:\FURY3X). FF6.exe imports no other path API
  (no PrivateProfile, DeleteFile, MoveFile…); the Steam cloud shim already rejected `..`.
  `FF6_PATHS_UNCONFINED=1` turns it off.
- **Smaller fixes.** Update now installs only with GitHub's SHA-256 (no digest: only the release
  page). The exported launcher drops the `autoplay`/`autoload` developer extras unless the build
  is debuggable.
- **Already fine:** not debuggable, allowBackup off, only MainActivity exported, receivers not
  exported, zip-slip check, no saved Steam token, no TLS overrides or WebView, the toolkit pinned
  by SHA-256, FF6.exe and the DLLs checked by SHA-1 at every build.
- **Tested on the Thor:** 0.5.1 installed over the debug-signed 0.5.0 in place (firstInstallTime
  kept, saves byte-identical; `dumpsys`: past signatures debug flags 1, release flags 17). The same
  APK re-signed with the debug key alone was refused: `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.
  On 2026-12-18, in the game: Play rebuilt once (~50 s) and applied the player's five exe patches
  from their private copies; title screen; the autosave loaded into the field at 60 fps; no
  "paths: refused". A patch file changed after its record, and an unknown .dif writing `.text`,
  each stopped at Play with their message and the game did not start. `am start … --ez autoplay
  true` only opened the launcher. Saves and mod files restored and checked afterwards.
- **Commit checks.** `.githooks` (turn on per clone: `git config core.hooksPath .githooks`)
  checks each commit for secret-looking text, key files and the other rules in `rules.sh`.
  `.gitignore` covers key files by name.
- **Left open:** archives from the catalog are not pinned to known hashes (a swapped Dropbox file
  could change pictures or music, not code, and only inside the game folder); a save state is a
  memory image and is trusted (it lives in the app's own folder); guest memory shares the low
  4 GB with the app.

## 2026-12-20 0.5.2: a build for devices whose low memory is taken (issue #13)

**Symptom.** On an AYN Thor (firmware 1.0.0.492, 16 GB) Play returns to the launcher:
`FF6.exe's address range 0x00400000-0x01E14000 is in use in this process (File exists)`, code 67.

**Cause.** Guest addresses were host addresses, so the game needed that range free, and Android had
something there. The report did not say what. Probably a larger Java heap limit
(`dalvik.vm.heapsize`): the region space is twice the limit and is asked for at 0x12C00000, below the
boot image near 0x70000000. Measured on the test Thor (firmware 1.0.0.377, limit 512 MB) by starting
`dalvikvm64 -Xmx<limit>` 20 times each:

| Limit | What is below 0x12C00000 | FF6.exe's range hit |
| --- | --- | --- |
| 512 MB | nothing | 0 of 20 |
| 576 MB | nothing | 0 of 20 |
| 768 MB | the region space no longer fits: it moves (0x01F00000-0x0C100000), or goes above the boot image and the large object space takes 0x00010000-0x30010000 | 13 of 20 |
| 1024 MB | the runtime did not start | no result |

(`app_process -Xmx` is no test: the system property overrides it.) The addresses are drawn again at
each boot, since every app is forked from zygote. Not confirmed on the reporter's device.

**Change: the shifted build.** The same lifted C, compiled with guest memory at 64 GiB.
- `src/host/guest_shift.h` redefines `ADDR()` with a constant base. The base is a multiple of 4 GiB,
  so truncating a host pointer still gives its guest address (GVA, RETP); only guest -> host needed
  work: GPTR, APTR, ASTR and A32 go through `hle_ptr`/`ADDR` (pcrecomp patch 0031), guest NULL stays
  NULL. Never cast a guest address to a pointer directly.
- The engine (`libff6engine.a`) is one archive for both: `ff6_boot.c` sets `g_mem_base` from the weak
  symbol `ff6_guest_base`, which only the shifted objects define.
- `build_on_device.py`: `FF6_GUEST_SHIFT=1` drops RECOMP_FLAT_MEMORY and adds the header. The lift is
  shared, so only the compile runs again. `guest_shift.h` is in no cache key of the normal build:
  its objects and lift are reused as before (compile.version and lift.version did not change).
- When: the game writes `files/device-build/low-memory-taken` (FF6_RANGE_TAKEN) when it stops with
  67, 70, 72 or 73 for a taken range, or `DeviceBuild.chooseLayout` writes it before a first build
  if the launcher's own process has the range taken (same zygote, same layout). The launcher then
  explains and offers the build (`offerShiftedBuild`); without an answer the next Play makes it. The
  normal library and objects are deleted at that point. The choice is kept: the shifted build runs
  whatever Android maps, and a reboot would otherwise flip it back and forth.
- Reports: `report.txt` has a "Memory layout" section (heap limits, whether the range is free, which
  build, the low mappings with their owners), and game.log names what holds a taken range.
- `FF6_TEST_IMAGE_CONFLICT=1` (env.txt) blocks FF6.exe's real range in the game process, in both
  builds. Use it only in a separate test package: the switch to the shifted build is permanent.

**Tested on the Thor** (separate test package with its own copies, removed afterwards):

| Check | Result |
| --- | --- |
| Normal build, nothing blocked | save loads, 59.7 fps, 909 CPU ticks in 30 s (30% of a core) |
| Normal build, range blocked | code 67 as in the issue, owner logged, marker written, launcher dialog |
| Build now | 245 s (the first normal build took 258 s); normal library removed |
| Shifted build, range blocked | same save loads, 59.7 fps, 923 ticks (30%), all 5 exe patches applied, sound |
| Shifted build, play | field, world map, a battle won, menu, autosave written |
| Later | no build, library kept, dialog stays away on reopening; the next Play switches and compiles |
| `gameRangeTaken()` under `dalvikvm64 -Xmx512m` / `-Xmx768m` | agrees with /proc/self/maps in 40 of 40 runs, 13 of them with the range really taken |
| 0.5.2 release APK over 0.5.1 | relinked in 1 s, no recompile, first frame 6 s after Play |

CPU and build times are one run each. Not tested: the launcher's check choosing the shifted build for a
first build on a device that needs it, and the reporter's device itself.

### Load Game opens on the last saved file

**Symptom.** Save States could load the wrong numbered file: with File 4 saved last, "File 4" loaded
File 2 and "File 1" loaded File 4. The autoload pressed right n-1 times, as if the page opened on File 1.

**How the game chooses.** `0x0049FE20` (and `0x004A3A40`, the page's second layout) sets the page's
tab (+0x874) from the byte at 0x01CB1B50: the file saved last, 1-5, or 0 for none (then File 1). It is
byte 0x10 of a 32-byte block kept in the container at +0x24, so at +0x34 there. `0x004E4200` reads the
block at startup and `0x004E7A40`, saving to a file, writes it.

**Fix** (`ff6_sdl2.c`, `autoload_first_tab`): callsite hooks at 0x0049F1B7 and 0x004A44BD put the file to
load in that byte while the page reads it, and put the number back at once. No presses depend on
the starting tab, wrapping or empty files any more. Nothing in the lift changed.

**Also fixed: no quicksave.** The title menu (`0x005C7000`) lists Continue, first, only when bit 1 of
0x014599BD says there is a quicksave (bit 0 is Load Game). Without it Load Game is one down, not two, and
by that list the old second down
would land on Exit (read from the code, not run on the old build). The autoload now leaves one out.

**Tested on the Thor** (test package, crafted save files): 28 of 28 loads right, by play time. Files 1-5
each with File 1, 4 and 5 saved last; Files 1-5 without a quicksave; Files 2 and 5 only, with and without
a quicksave and with no last file; File 3 only; Continue. The stored number was unchanged each time. The
shifted build was not run with this fix (same engine code).

A crafted container needs the block at +0x24 from a real one: the game takes the file for one without
saves unless 1B E4 repeats at +0x3C.

## 2026-12-20 Security and privacy review (0.5.3)

The whole app was read for what it sends, stores, logs and accepts from outside. No analytics, device
IDs or secrets were found. Changed:

- **Update status (`MainActivity`, manifest).** Before Android 13 the receiver for AppInstaller's status
  was open to every app, and it starts the screen named in the message, so another app could have had
  any screen opened with AtmaRecomp's rights. The sender now needs the signature permission
  `<package>.UPDATE_STATUS` on every version; Android 13+ also keeps RECEIVER_NOT_EXPORTED.
- **Steam sign-in.** `LogOnDetails` fills in the device's maker and model unless `machineName` is set. It
  is now "AtmaRecomp".
- **User-Agent.** HttpURLConnection's default names the device and firmware. Mod downloads and Cloud
  transfers now send "AtmaRecomp".
- **Reports and logs (`PrivatePaths`).** Chosen folders, other folders in shared storage, SD card IDs,
  picked folders' addresses and the steam-achievements folder are starred out, character by character,
  so binary tombstones stay readable. report.txt describes a chosen folder instead (where, length,
  spaces, other letters).
- **Launcher tombstones** are left out of the report: they hold memory, and that process holds the Steam
  sign-in. ANR traces and the game's tombstones stay.
- **Report a problem on Android 10-12.** It used `InputStream.readAllBytes` (API 33), so it would have
  failed there. Found by reading; there was no such device to try it on.
- **bcprov 1.77 to 1.87.** OSV listed 10 advisories for 1.77 and none for the app's other libraries.
- **Cleartext** is off in the manifest too. **env.txt** sets only `FF6_` names.
- **Build.** `gradle/verification-metadata.xml` holds each dependency's SHA-256, and the wrapper checks
  Gradle's. After changing a dependency, run `gradlew --write-verification-metadata sha256
  :app:assembleRelease :app:lintDebug` and review the diff. It was written on Windows: another system
  needs its own aapt2 entry.

**Tested on the Thor** (test package, removed afterwards):

| Check | Result |
| --- | --- |
| Update status from another app (shell), pre-13 path forced | refused: "Permission Denial ... requires ...UPDATE_STATUS" |
| Update status through the app's own PendingIntent, same path | arrives |
| AES-CBC, AES-ECB, SHA-1 with bcprov 1.87 against Android's own; JavaSteam's symmetric code; RSA-OAEP | 21 of 21 |
| Report and saved log with made-up folder, card and Steam names | none left; the tombstone still parses |
| Crash of the launcher and of the game | both recorded; only the game's tombstone is in the zip |

Not tested: a Steam sign-in, game download or Cloud transfer with the new library (they need a phone to scan
the code), a whole update from GitHub, and Android 10-12 itself.

**Steam features marked experimental.** They stay untested end to end, so each Steam row in Game Files
says Experimental, each Steam prompt warns that it may not work, and download, repair and sign-in recommend
copying the game folder from a PC. Setup lists Help copying before the Steam button. README says the same.
