# Handoff: hardening pass 2, Settings, in-game settings (updated 2026-12-04, 09:50)

Where the second hardening pass stopped, what changed, and what is left. Read this first when the
work resumes. Nothing below is committed: the user commits.

## State

- Git HEAD `fbb8487` ("running full test part 1"). Two passes sit uncommitted on top of it:
  1. **In-game/companion pass** (finished; written up in `docs/NOTES.md`, "2026-12-04 M6: in-game
     and companion hardening pass"): `CompanionView.java`, `GameActivity.java` (Load gives up after
     30 s, the shorter speed notice), ROADMAP ticks.
  2. **This pass** (below), written up in `docs/NOTES.md` ("2026-12-04 M6: hardening pass 2"),
     `docs/ROADMAP.md` and `README.md` (Settings, M6 row). Plus this file.
  3. **Settings page and in-game settings** (asked after the save loading; below), written up in
     `docs/NOTES.md` ("2026-12-04 M6: the Settings page and in-game settings"), ROADMAP, README.
- On the Thor: APK sha256 `1ec34fe0…`, installed in place on `com.ff6recomp.atmatest`. It contains
  every change above.
- The kit's engine archives changed (autoload, audio mute, loading boost) but not its compile key
  (`include/portable_guest.h` sha256 `ea5176db…`). After an install, the Thor relinks the game for
  about a minute on the first start; it does not recompile it. The user saw that wait as "loading
  is stuck".
- The user's save is restored and checked by sha256 after both test sessions:
  - `data` cf3e96ad…, autosave e23cddbb…
  - two kept states from 00:08 (75324782…, 0aa8cfd1…)
  - `ff6recomp.xml` fdc7a9b1…, `ff6companion.xml` 07618a5e…
  - The Thor was left asleep.

## The user's request for this pass (verbatim items)

1. Every battle command from the companion's battle menu: Magic (category tabs), Blitz, Bushido,
   Lore, Rage, Dance, Throw, Tools; choosing enemies by name; battles with a full party of four.
2. Items used from the companion outside battle: Phoenix Down, Ether, status cures, Elixir,
   Megalixir, Tent (only Potion has been tried).
3. Fix the current party number (it read 0, so split parties got the wrong members).
4. Widescreen: the world map, the camera stopped at a map's left or right edge, characters
   standing in the side areas.
5. Untranslated instructions (bsr, pmulld, fisttp, lock): which does the game reach; fix them.
6. Last roadmap items: frame rate, controller button mapping. Achievements were not asked for.

## Done in this pass

### Current party (item 3): done, checked on the Thor
- `src/host/ff6_companion.c`: `CURRENT_PARTY 0x1CF5`, `party_number()`.
- The game's party table (0x00476040) has SNES $1600 as its base and keeps the current party at
  +0x6F5, which is $1CF5. The SNES address $1A6D means something else in this port.
- Its slot lookup (0x00475D50) counts a party value of 4 as 3. The snapshot numbers members the
  same way.
- On the Thor: `cparty` reads 1, and Terra, Wedge and Biggs read party 1. It used to read 0.
- Not tested in a split-party scene (that needs a later save).

### Untranslated instructions (item 5): done, nothing to fix
- `bsr` and `lock cmpxchg` are already translated.
- `pmulld` (FF6.exe 0x0041F4BA, 0x0041F4C9) and ftgl's `pmaxuw` (from 0x10132525) are real code, but
  each sits behind the CRT's `cmp __isa_available, 2`:
  - the flags are FF6.exe 0x01CAE2E8 and ftgl 0x10179790;
  - the CRT sets 2 only when the CPU reports SSE4.2;
  - our cpuid (`ff6_guest_cpuid`, `portable_guest.h`) reports SSE2 only, so the game never takes
    those paths.
- `fisttp` (0x004DE4C1, 0x004FFD09), the msvcp120 sites (`fbstp`, `pmuludq`, `ficomp`,
  `fcmovnb`), and all the `int`/`aaa`/`salc`… sites are data decoded as code.
- The explanation is a comment above `recomp_unimpl` in `src/host/ff6_runtime_hooks.c`.
- **Do not edit `portable_guest.h` for comments.** It is part of the kit's compile key, so any
  change makes every user's Thor recompile the whole game.

### Frame rate (item 6): done, checked on the Thor
- Frame log in `src/hle/ff6_sdl2.c` (`frame_rate()`): every 1024 game frames it writes the fps,
  the slowest frame, the count of frames over 25 ms, the scene (`ff6_companion_scene()`: battle,
  world or field) and how many frames are shown. Example:
  `5120 frames presented: 177.2 fps, slowest 509.0 ms, 3 over 25 ms (battle, 1 in 4 shown)`.
- Measured on the Thor (Narshe Mines, widescreen):
  - field: 59.7 fps, slowest frame 22–40 ms, 0–4 frames over 25 ms per window;
  - battle at 1×: 59.7 fps, 1–3 frames over 25 ms per window.
- **The bug it found:** battle speed works by running the frame limiter N times faster.
  Android's buffer queue blocks every swap at the panel's refresh rate, whatever the swap
  interval. So 4× ran at 119.8 fps on the Thor's 120 Hz screen, which is only 2× real speed, and
  on a 60 Hz screen 2–4× would give no speedup at all.
- **The fix:** `ff6_sdl_present_every(n)` (ff6_sdl2.c, called from `apply_speed` in
  ff6_companion.c) shows one frame in N during a sped-up battle and skips the swap for the rest.
  The game runs 60×N frames a second and the screen gets 60.
- First check:
  - Auto (4×) won a battle in about 4 s.
  - The battle drew correctly (screenshot).
  - The mixed log window (field + battle load + the short 4× battle) averaged 177 fps, past the
    old 120 cap.
- Verified 08:30: 4× 239.1–239.4 fps (1 in 4 shown), R3 to 2× 119.9 (1 in 2), 3× 179.8 (1 in 3),
  0 frames over 25 ms; the battle drew correctly; back in the field 59.7 fps, 1 in 1.

### Controller button mapping (item 6): done, checked on the Thor
- New `android/app/src/main/java/com/ff6recomp/PadMap.java`:
  - each game function (Confirm A, Cancel B, Hint/Auto X, Menu Y, L, R, Start, Select, Battle
    speed R3) maps to a button, and every change swaps two buttons, so the map always stays a
    permutation;
  - it is stored as `pad_map` ("function=button" Android key codes) in `ff6recomp.xml`.
- `MainActivity`: Settings → "Controller buttons" (`choosePadFunction`, `chooseButton`). It also
  offers "Standard layout", and "Restore default settings" clears it.
- `PlayJob` passes it as the `pad_map` extra.
- `GameActivity.dispatchKeyEvent` rewrites a physical controller's key codes (`PadMap.remap`)
  before SDL reads them:
  - only `KEYCODE_BUTTON_*` codes change; the touch controller is not remapped;
  - the companion's Menu button presses `padMap.physicalFor(Y)`, so Menu still opens the menu
    after a remap.
- No native change was needed.
- Verified on the Thor with A and B swapped (`pad_map` = `96=97,97=96`): physical B confirmed and
  opened Items; physical A cancelled back out level by level.
- Verified 08:30 with Menu on X (set through the launcher's dialogs):
  - physical X opened the menu and B closed it;
  - the companion's Menu button still opened it;
  - Y hid the hint banner.
  - The dialogs and the Settings row were screenshotted. The labels were then tidied ("L button: L"
    in the list; just "L" in the chooser while L does its own job).
- Not exercised: R3 moved elsewhere, and "Standard layout" / Restore default settings (both just
  remove the pref).
- Background: the game has its own per-device mapping in `userdata/settings.bin`.
  - Records cover the keyboard, "Xbox Wireless Controller" and the touch pad: 25 actions, indexed
    like SDL's buttons.
  - The 2015 launcher's Input Configuration edited it; the loader is 0x005CBB30.
  - Not used; documented here only.

### Observed, not caused by these changes
- After backing out of a submenu (Items) to the top of the main menu, the first B is ignored and the
  second closes the menu. Same with and without the remap. A freshly opened menu closes on the
  first B every time (3/3). Not investigated; maybe the original game's behaviour.

### Loading a save from Save States (asked 08:36): done, checked on the Thor
- The user's "Loading your save stays up while the music plays" was my 08:31 test with a wrong play
  time. The cover now can't hang (incremental log read, 20 s/60 s limits), and the load is quiet
  and fast: 8x with the sound off until the save is up, about 4 s from the tap instead of 13.
- A truly instant load (straight into the field) is not possible without reverse engineering the
  title; see NOTES "loading a save from Save States".
- Files: `src/hle/ff6_sdl2.c` (autoload), `src/hle/ff6_xaudio2.c` (mute, fade-in),
  `src/host/ff6_companion.c` (`ff6_companion_boost`), `ff6_hle.h`, `GameActivity.java` (cover),
  `MainActivity.java` (`|place`), `res/values/themes.xml` + manifest (`Ff6Game`).

### Settings page (asked after the save loading): done, checked on the Thor
- The full list and the reasons are in NOTES. In short: sections, ◀ ▶ in place, a description per
  row, resolution, game volume, frame rate counter, screens-off time, touch size/opacity/vibration,
  starting battle speed, autosave interval, and a press-to-bind Controller buttons page.
- Files: `MainActivity.java` (CRLF: keep it CRLF), `GameSettings.java` (new), `Ff6Menu.java`
  (`Row.onFocusChange`), `GameActivity.java` (extras), `TouchControls.java`, `ff6_sdl2.c`
  (render scale), `ff6_xaudio2.c` (`FF6_VOLUME`).

### In-game settings by side swipe (asked during the Settings test): done, checked on the Thor
- `GameMenu.java` (new): the sheet. `GameActivity.java`: opening, the pad and swipe, the live
  changes, the hand-off file, Leave game, the first-use tab.
- Native: `ff6_pause` / `ff6_audio_pause` / `ff6_audio_volume` (`ff6_sdl2.c`, `ff6_xaudio2.c`);
  `ff6_autosave_minutes`, `ff6_leave_save` / `ff6_leave_state`, `ff6_companion_can_save`
  (`ff6_companion.c`); JNI in `ff6_game_jni.c`. The kit's compile key did not change.
- Two traps, both explained in NOTES: one swipe only shows the bars under sticky immersive (so the
  game sees the swipe itself), and the default focus highlight veiled the game after pad use.
- Not exercised: the "can't save" Leave notes (need a battle or a scene) and the stick's repeat.
- `game.py restore` now also deletes `files/settings_from_game.properties`.

## Left to do

1. **Needs a later-game save from the user.** Only the Narshe Mines save is on hand: 3 members,
   only Potions. These items need it:
   - battle commands (item 1);
   - field items other than Potion (item 2);
   - the split-party check of the current party fix (item 3);
   - widescreen world map, map edges and side sprites (item 4).

   Ask the user for a save. Making one by editing a Continue slot is possible in principle, but
   the inventory's place in the slot is still unknown.
2. Everything else in the request is done and written up. When the user asks for status: about 65%
   of the hardening list. Items 3, 5 and 6 are done; 1, 2 and 4 are blocked. All of the work that
   can be done without a later save is done. The Settings page and the in-game settings are 100%
   (two edge cases untested, above).
3. Still open on the roadmap but not asked for: achievements stand-in.

## Testing notes (Thor)

- Scratch driver `game.py` is in the session scratchpad (may be cleared). Its commands:
  - `backup` / `restore`: go through run-as and check sha256;
  - `pref KEY VALUE`: now adds a missing key;
  - `launch`, `shot`, `btn`, `walk`, `tap`, `json`, `log`, `sleep`.
- **Autoload:** `--es autoload c:<play seconds>`, where the number is the save's play time; the
  load counts as done within +120 s of it. For the Narshe save, use `c:2450`. A wrong number makes
  it keep pressing A in the field for 30 presses.
- **Buttons:** `/dev/input/event9` codes A 304, B 305, X 307, Y 308, L 310, R 311, Select 314,
  Start 315, L3 317, R3 318. The D-pad is a hat (`walk`), so it arrives as motion events.
- **In-game settings:** `input -d 0 swipe 1915 300 1450 300 200` (right edge) opens it; L3 opens it
  with the cursor. To see the first-use tab again, delete `shared_prefs/ff6game.xml` (restore does).
- **Companion deck taps** (`input -d 4 tap X 1013`): Menu 110, Save 314, Load 518, Speed 721,
  Battles 925, Auto 1129.
- **Each session:** back up, then restore right after, and sleep the Thor. Check `mWakefulness` and
  the live save's hashes before starting: the user plays on the Thor between sessions.
- **No env.txt.** Prefs for a session go through `game.py pref` and are restored with the backup.
- **Builds:**
  - `python tools/prepare_device_kit.py` (about 7 s when only engine code changed);
  - then from `android/`: `gradlew.bat assembleDebug -I ../analysis/atma-testing.gradle`;
  - then `adb install -r` in place. Never a new package id.
- **PC backup of an older save:** `analysis/thor-save-backup-2026-12-04-before-ingame-test/`. It is
  the user's; mention it, don't delete it.
