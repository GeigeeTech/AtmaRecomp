# AtmaRecomp

<p align="center">
  <img alt="version" src="https://img.shields.io/badge/version-0.5.3-brightgreen"> <!-- PEANUTS -->
  <img alt="license" src="https://img.shields.io/badge/license-GPL--3.0--or--later-blue">
  <img alt="platform" src="https://img.shields.io/badge/platform-Android%2013%2B-green">
</p>

<div align="center">
 <a href="https://ko-fi.com/geigee"><img src="https://img.shields.io/badge/Support_me_on_Ko--fi-F16061?style=for-the-badge&logo=ko-fi&logoColor=white" alt="Ko-fi"></a>
</div>


![AtmaRecomp banner](docs/images/banner.svg)

FINAL FANTASY VI (PC, the 2015 Steam release) statically recompiled from its 32-bit x86
`FF6.exe` to native ARM64 Android, with an Atma Weapon-style mod launcher. Supports Android
handhelds and phones, including devices with a second display.

> **This repository contains no game code or data.** You need your own copy of FINAL FANTASY VI
> (the 2015 Steam release, app 382900). The code that runs the game is generated from **your**
> `FF6.exe`; nothing derived from the game is published here.
> Not affiliated with or endorsed by Square Enix. FINAL FANTASY is a trademark of Square Enix.

## Development

AtmaRecomp is developed with AI-assisted coding tools. The libraries and mods it builds on are listed
under [Credits](#credits-and-licenses).

See the [engineering log](docs/NOTES.md) for development and device testing notes, and
[GitHub Releases](https://github.com/GeigeeTech/AtmaRecomp/releases) for APK downloads and release notes.

## What you get

- The game running natively: no emulation, no Wine. The Windows libraries it calls (SDL2,
  OpenGL 1.x, XAudio2, the VS2013 C/C++ runtime, Steam) are answered by native Android code.
- Sound through AAudio and the device's controller: A confirms, B cancels, Y opens the menu,
  X shows the hint. In a battle, X switches Auto Battle and R3 steps the battle speed: 1×, 2×,
  3×, 4×, then back to 1×. Out of battle, R3 steps the game speed the same way: walking, the world
  map and scenes run faster, while menus stay at 1×. The music keeps its normal tempo and the play
  clock keeps real time at any speed. A notice in the corner shows the new speed.
- On-screen touch controls in the game's window style for devices without a controller.
- Portrait play with the game at the top, the live companion in the middle, and touch controls below.
- Saves: the five numbered files, Quicksave and Continue, kept in `userdata/` next to your game
  files.
- Save states from the companion.
- Experimental: Steam downloads and file repair, achievement sync with a bottom-right unlock popup,
  and Steam Cloud save transfers. See [Steam features](#steam-features-experimental).
- An autosave every minute of play, only where the game would let you open its menu. It goes
  into its own file, so your Continue slot and numbered files are never touched.
- Widescreen (16:9) on the field and the world map. Battles and menus keep the game's 3:2.
- Random battles at None, Half, Normal or Double the game's rate.
- All 12 languages in your copy of the game: Japanese, English, German, French, Italian, Spanish,
  Simplified and Traditional Chinese, Korean, Thai, Russian and Brazilian Portuguese. Choose one
  in Settings or while you play. The launcher, the in-game settings, the build screens and the
  second screen (companion, map and story guide) switch to it too, using the game's own names for
  places, characters and items. The mod pages' sections and option names are translated; mod names
  and mod files stay as their authors wrote them.
- A pre-game mod launcher with Atma Weapon's presets, gameplay and graphics options, and
  previews for the game's 75 songs. The catalog is bundled with the launcher.
- Atma Weapon's mods applied without changing your game folder, including `.7z` and `.zip` archives
  layered in the installer's order, code patches to `FF6.exe` (Defilter, Sane UI, sprint shoes and more),
  and its ROM patches (Nightmare, difficulty, Celes restoration).
- Auto battle: the game's own Auto Battle, switched with X in a battle or from the second
  screen. It stays on from battle to battle until you turn it off, and plays battles at 4×.
- On a dual-screen device, a second screen with the party live: levels, HP and MP, status, gil
  and steps, and a deck of buttons (Menu, Save, Load, Speed, Battles, Auto).
- Automatic checks for newer stable releases on GitHub, with a setting to turn them off.

## Features in pictures

### Dual-screen play on AYN Thor

![A front-facing Rainbow AYN Thor with FINAL FANTASY VI on top and the Party companion below](docs/images/ayn-thor-dual-screen.svg)

Play on the top screen. Tap a party member on the lower screen to see their HP, MP, and equipment.

### Second-screen companion

![Party tab with live HP and MP, equipment details, and the save and load buttons](docs/images/companion-party.png)

Tap a party member to check stats and gear. Save and load from the bottom row.

### Battle companion

![Battle companion showing Ymir's HP, Wedge's turn, and the OK and Back touch buttons](docs/images/companion-battle.png)

Track enemy HP and confirm your target from the lower screen.

### Launcher

![AtmaRecomp launcher with the Play button, last save, party preview, and main navigation](docs/images/launcher.png)

See your latest save and party before you play, or open mods, save states, and settings.

### Atma Weapon mods

![Mods Options showing the Remastered and Classic SNES presets, mod groups, and Install selection](docs/images/mods-options.png)

Choose a preset or customize individual mod groups, then install your selection.

## Playing

The APK contains the launcher and build tools. The first **Play** lifts `FF6.exe`, `msvcp120.dll`,
and `ftgl.dll` from your game folder and compiles them on the Android device. Later
launches reuse the result. A newly selected executable code patch can trigger a rebuild.

1. Install the APK on an arm64 Android device (Android 10 or later).
2. Copy your whole 2015 Steam `Final Fantasy 6` folder from a computer to the device's internal
   storage. This is the recommended way; the in-app Steam download is
   [experimental](#steam-features-experimental). The folder includes `FF6.exe`,
   `main.obb`, `msvcp120.dll`, `ftgl.dll`, and the loose `obb/font/` files. The supported
   `FF6.exe` has SHA-1 `235bc6bfaa4950c3fb2e8c1ab70509fd6258e359`.
3. The first launch walks you through setup in three steps:
   - **Game folder:** select the folder you copied.
   - **Preset:** pick one of Atma Weapon's presets, or **Customize mods** to go through the
     option groups one at a time. The catalog and its preview pictures come with the app.
   - **Play:** see what Play will do.
4. Press **Play**. It downloads the mods you chose that are not on the device yet, then builds
   the game. The first build takes several minutes depending on the device. When it starts,
   choose how it runs:
   - **Fast** adjusts the number of workers to the device's CPU and available memory and keeps the screen on.
   - **Screen off** lets the display sleep during the build. When it finishes, the
     game waits for you to press **Start**.

   A canceled build reuses the work already done when you press **Play** again. Later launches
   take a few seconds.

For local development, you can also use `adb push` to copy the game folder to
`/sdcard/Android/data/<application-id>/files/game`.

While you play, the game shows **Saved** in the corner after each autosave. With no input for
three minutes, the screens are allowed to turn off (Settings → Screens turn off).

**Settings while you play.** Swipe in from the left or right edge of the screen, or press L3, and
the game pauses under a settings panel:
- game speed, battle speed, random battles, autosave, game volume, language, frame rate counter, screen
  timeout, touch controls, companion screen, game layout, game orientation, [cheats](#cheats) and controller bindings;
- each change applies at once and is kept for the next time;
- **Resume** (or B, Start, L3, a tap beside the panel, another swipe) carries on;
- **Leave game** autosaves first where saving is available. If the save fails or takes too long,
  choose **Stay** or **Leave anyway**.

A tab at the right edge shows the swipe until you have opened the panel once. Change resolution
and aspect ratio in the launcher's Settings before starting the game. Device sleep
pauses game audio.

## Cheats

Open **Settings → Gameplay → Cheats** in the launcher, **Extras → Cheats** on the companion,
or swipe in from either edge during play and select **Cheats**. All three menus share the
same choices. The companion editor pauses gameplay until you close it. Cheats start off. Turning
them off stops further changes and keeps your choices for next time.

- **Character editor** sets Vigor, Speed, Stamina and Magic (1–128), Max HP (1–9,999)
  and Max MP (1–999). Leave a field blank to let the game manage that stat. **Default**
  clears that character's overrides. Overrides apply across saves when the character
  is in a party and you regain control outside battle.
- **Abilities** teaches, per character, the abilities the game otherwise hands out over the
  whole story. Each switch is one character's set:
  - **Skills:** Cyan's 8 Bushido, Sabin's 8 Blitzes, Strago's 24 Lores, Mog's 8 Dances and
    Gau's 253 Rages (every Rage the Veldt can teach).
  - **Magic: every spell:** all 54 spells, separately for each character from Terra to Gau.

  A set is learned whole the next time the party is on the map. A Skills set is ready before
  that character joins. During play, each line shows how much the party has learned so far,
  such as "3 of 24 learned". **Turn all on** and **Turn all off** change every switch at once.
  What a character learns stays in the save, even if you turn the switch off later. Not
  included: Terra's Morph, which a story scene unlocks; Edgar's Tools, which are items (use
  **Drop item**); and Gogo, who uses the other characters' commands.
- **Gil multiplier** offers 0.5×, 1×, 2×, 5×, 10× and 100×. **EXP multiplier** offers
  0.5×, 1×, 2×, 3× and 4×. Both start at 1× and apply to battle rewards independently.
- **Drop rate 100%** guarantees a drop from each defeated enemy with a drop item.
- **Drop item** replaces the normal roll, even for enemies with no drop. Choose an item by
  ID and name, then set **Count per enemy** from 1 to 99. For example, selecting
  **#28 Ultima Weapon** and a count of 2 gives four after defeating two enemies. Stacks
  cap at 99. Choose **Default** to use the enemy's own drops again.

**Keep a separate save before experimenting.** Turning cheats off or clearing an override
doesn't undo stat changes, learned abilities or rewards already recorded in a save.

## Launcher

- **Mods Options** and **Downloaded Mods:** see [Mods](#mods).
- **Save States:** start the game from any save: the game's own saves, the autosave, or a save
  state from the second screen. Save states can be deleted here. The game opens on the save in
  about 4 s, behind a quiet "Loading your save" screen that names it.
- **Settings:** each row says what it does. ◀ ▶ change the value; A opens the list of choices.
  Changes apply the next time the game starts.
  - **Language:** Game language, one of the 12 the game has. Menus, dialogue and names use it, and
    so does the app's own text (launcher, in-game settings, second screen).
  - **Display:** Game layout, Game orientation, Launcher orientation, Aspect ratio (Original 3:2,
    Widescreen 16:9 or Fill screen), Resolution (Lowest
    to Full; lower is cooler and easier on the battery), Frame rate counter, Booster icons,
    Screens turn off (after 3, 10 or 30 minutes without input, or Never). **Booster icons** (on
    by default, also in the in-game settings) keep small icons in the game's top corner while a
    booster is on: fast-forward with the game speed, crossed swords with the battle speed, the
    random-battle sign (crossed out for None, ½ or 2×), and a star while cheats are on. **Fill screen (stretch)** stretches the
    original picture, including menus and battles, to the edges of the game area. In portrait
    the game takes the top half when the companion or touch controls need space below.
    With **Game orientation → Auto**, a dual-screen handheld with a controller and an
    active companion display keeps the game horizontal. Pick **Portrait** or **Landscape**
    under Game orientation to request a specific rotation independently of the layout.
    **Launcher orientation** controls the main menu, welcome and setup pages separately.
    In portrait, Play and the menu commands sit above the current page. Choose **Auto** to
    follow the device. A device-wide rotation lock or a multi-window session may override
    either choice. Check the device's forced landscape setting if Portrait stays horizontal.
  - **Controls:**
    - **Controller buttons** opens its own page. Pick a game function (Confirm, Cancel,
      Hint/Auto battle, Menu, L, R, Start, Select, Speed), then press the button you want
      for it; the two buttons swap. **Standard layout** puts them all back.
    - **Touch controls** (Without a controller, Always or Never), with their size, opacity and
      vibration.
  - **Gameplay:** Game speed and Battle speed to start with (1× to 4× each), Random battles (None, Half, Normal or
    Double), [Cheats](#cheats) and Autosave (every minute, 5 or 10 minutes, or Off).
  - **Sound:** Game volume, under the system volume.
  - **Second screen:** Turn the companion on or off for both portrait play and dual-screen devices,
    and **Dim during cutscenes** (on by default, also in the in-game settings): the companion dims
    while a scene or dialogue plays and brightens when you have control again. A tap wakes it for
    10 seconds; that first tap only wakes it, so it never presses a button by accident.
  - **Storage:** **Game files and mods** in the **Default** folder (the app's own, removed with the
    app) or **Choose a folder** anywhere on the device or its SD card (needs Android's "All files
    access"; the folder survives uninstalling). Moving copies the game folder, its saves and the
    downloaded mods (about 1.3 GB with a full Atma Weapon set) with a progress bar, and deletes the
    originals only after the whole copy succeeded; Cancel leaves everything where it was. Picking a
    folder that already holds AtmaRecomp's files uses them as they are, so a reinstall finds its
    game and mods again. The built game, unpacked mods and save states always stay in the app's
    own folder: Android runs no code from shared storage, and unpacked files are read and written
    during play.
  - **Launcher:** Menu wallpaper, **Check for updates**, Notifications, and Restore default
    settings (mods and saves stay). Update checks are on by default. When a newer stable release
    is available, the launcher shows **Update available** at startup. **Update now** downloads it
    with a progress bar, checks it against the release's SHA-256, and hands it to Android's own
    install prompt; saves, settings and mods are kept. The first time, Android asks to allow
    AtmaRecomp to install apps. **What's new** opens the release page.
- **Game Files:**
  - **Choose game folder**, **Run setup again**, and **Repair game files**. **Repair game files**
    clears downloaded mods and keeps saves.
  - **Download from Steam…**, **Repair from Steam**, **Steam achievements**, and **Steam Cloud saves**
    (all [experimental](#steam-features-experimental)).
  - **Sign in to Steam** becomes **Sign out of Steam** while the session is active.
  - **Report a problem** saves one report file (*AtmaRecomp report ….zip*) to Download/AtmaRecomp:
    the logs, your settings, mod selection and mod files, and Android's records of how the app
    closed (crashes, ANRs, low memory), with their traces. It has no saves, passwords or Steam
    sign-in, and the names of your folders are starred out. **Open GitHub** opens the
    [GitHub form](https://github.com/GeigeeTech/AtmaRecomp/issues/new/choose) with your device and
    version filled in, where you attach the file; **Share** sends it another way.
  - **Download build log** and **Download game log**. Each saved log starts with the app version,
    device, Android version, chip, GPU, memory and screens.

## Steam features (experimental)

> **These features are experimental and may not work.** A full sign-in, download, achievement sync
> and Cloud Save transfer have not been tested. The recommended way to add the game is to copy its
> folder from your computer ([Playing](#playing), step 2). The game, mods and saves need no Steam
> sign-in. Keep a copy of your save before using Steam Cloud saves.

These features use **FINAL FANTASY VI (Old ver.)**, Steam App ID `382900`. Steam checks that your
account has access to the 2015 edition. The store page lists it as retired.
[FINAL FANTASY VI (Old ver.) on Steam](https://store.steampowered.com/app/382900/FINAL_FANTASY_VI_Old_ver/)

Open **Game Files → Sign in to Steam**, then scan the QR code and approve the sign-in in the official
Steam Mobile app. Game downloads, repairs, and Cloud Save transfers can also open the sign-in prompt.
Passwords and Steam Guard codes stay with Valve. AtmaRecomp connects directly to Steam and keeps
the temporary sign-in token in memory for the session. After the app closes or the session expires,
scan a fresh QR code.
[Steam Guard QR sign-in](https://help.steampowered.com/en/faqs/view/7EFD-3CAE-64D3-1C31)

- **Download from Steam…** downloads and verifies the game files. If interrupted, choose it again
  to reuse verified files and chunks, even after a fresh sign-in.
- **Repair from Steam** checks the base game against Steam's manifest and fetches missing or damaged
  data. Your saves and launcher-managed mods stay in place.
- **Steam achievements** sync automatically after sign-in. Earned achievements show a brief popup
  in the bottom-right corner of the game screen. If the connection drops, pending unlocks stay on
  the device and sync when the same Steam account reconnects.
- **Steam Cloud saves** transfers the game's save file on request. **Use Steam copy** imports it,
  and **Upload local copy** sends your current save to Steam. A differing copy is backed up in
  `states/cloud-backups/` under the app's files folder before replacement. Launcher Save States
  and the launcher autosave stay on the device.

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

   In **Music**, highlight an arrangement and choose **Preview**. In **Mods Options**, new preview
   downloads are temporary. **Use selection** keeps the chosen arrangement if it was downloaded
   during the preview. Choosing **Original** or **Cancel** clears the temporary copies for that
   song. Previously downloaded arrangements stay available.
2. Choose **Install selection**. The launcher downloads missing files from the catalog and
   reuses files already on the device.
   - **To download** lists what is still missing.
   - **Add mod file** imports a local archive or patch.
   - **Install and play** finishes the setup, then starts the game.
3. **Downloaded Mods** shows only the files on the device. Use **Music → Preview** to hear an
   installed arrangement, or **Delete mods** to remove downloaded files.

Archives are unpacked once and loaded in Atma Weapon's order. The launcher patches a copy of the
ROM from `main.obb`, and the game applies executable patches to its mapped image. Windows-specific
utilities, launcher tweaks, and ReShade require the PC installer.

## Second screen

Choose **Settings → Display → Game layout** in the launcher, or swipe inward from either
edge or press **L3** during play and change **Game layout**. Enable **Companion screen**
in that menu or **Settings → Second screen → Companion** in the launcher to see the live panel.
With **Dim during cutscenes** on, the panel dims during scenes and dialogue and brightens when
you have control; tap it to wake it.

- **Landscape** puts the game on the higher-resolution screen and the companion on the other.
  To reverse them, open **Settings → Second screen → Swap screens** or change **Swap screens**
  from the in-game settings. **On** moves the game to the other screen, **Off** keeps it on
  the launcher screen, and **Auto** uses the launcher screen if the resolutions match.
- **Portrait** places the companion below the game and above the controls in a tall window.
  Tap the gamepad button to hide the controls and enlarge the companion, then tap again to restore them.
- **Adaptive Split** fits the game across the top and puts the companion below it when there
  is room. Touch controls sit beside the companion on wide tablets and below it on phones.
  Tap the gamepad button to give the companion the whole lower area. Tap it again at the
  top left to restore the controls. In short windows, the companion uses a second screen
  if one is available or opens from a movable button over the game. The layout adjusts
  during play as you resize the window or connect a display.
- **Side by side · right** and **Side by side · left** put the companion on the chosen side
  of the game in a wide window. The game stays as tall as the screen at its own aspect ratio,
  and the companion uses the space left beside it, at least a quarter of the width. On a 21:9
  phone, a Widescreen picture fills the height and the companion takes the side bars instead
  of the game being stretched. Drag the gold arrow horizontally and release to resize.
  Both sides share the saved width. Drag back near the original position to snap to the
  default width. Tap the arrow to hide the companion and tap again
  to reopen it. Smaller or upright windows use Adaptive Split until there is room again.
- **Floating companion** adds a movable button over the game. Tap it to open the panel,
  then drag the title bar to move the compact panel. Use **+** to expand and **−** to
  return to its previous position. Tap **×**, tap outside or press Back to close the
  companion. The game keeps running.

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
- **Extras** keeps game speed, battle speed (1× to 4× each) and random battles within reach.
  - **Cheats** shows whether [cheats](#cheats) are on. Tap to open the editor.
  - **Player info** shows steps and progress for Espers, Bushido, Blitzes, Lores, Rages and
    Dances. Tap **Back** or **Extras** to return to the controls.

The journal book lists places visited this session. Tap a place to see its route on the map.

The deck:
- **Menu** opens the game's menu.
- **Save** keeps a save state. It works only where the game would let you open its menu.
- **Load** returns to the latest save state from anywhere: battles, menus, scenes, the world map
  and the title. On a town or dungeon map it reloads in place. Anywhere else the game restarts
  straight into the save behind a "Loading your save…" screen, which takes a few seconds.
- **Speed** steps the speed for the scene, like R3: the battle speed in a battle, the game speed
  everywhere else (1×, 2×, 3×, 4×). It shows the current one.
- **Battles** cycles the random-battle rate for this session.
- **Auto** turns the game's Auto Battle on or off, in or out of battle. It always matches the
  game's own Auto Battle button.

## Building

Windows, with the Android SDK, NDK 28.2.13676358, CMake 3.31.6, JDK 17, and Python 3.11 or later.
The build uses no Steam game files on the PC.

```powershell
.\tools\setup.ps1
python tools\prepare_device_kit.py
python tools\prepare_atma_previews.py "path\to\Atma Weapon.exe"
cd android
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\AtmaRecomp-debug.apk
```

The kit takes LLVM, Python, Capstone, and the Android sysroot from the pinned, checksum-verified
[Android toolchain release](https://github.com/bhuiyah/ff7-recomp-android/releases/tag/v2.0.10).
Run `tools/prepare_device_kit.py` again after changing the runtime or lift tools. To update an existing
installation that uses a custom application ID, build with `-PatmaApplicationId=<installed-id>` and
the same signing key. For local debugging with an existing three-module `gen/`, `assembleDebug -Pff6DesktopLift` embeds that desktop lift.
The desktop-lift APK contains code generated from your copy of the game and is for private use.

Release APKs (`assembleRelease`) are signed with AtmaRecomp's release key, which is kept outside
the repository. `tools/sign_release.ps1` signs them with APK Signature Scheme v3 and the proof of
rotation from the debug key that signed 0.5.0 and older, so those installations update in place.
Without the key the build fails; `-PatmaDebugSignedRelease` keeps a debug-signed release APK for
local tests, which can't update an official installation.

## Privacy

AtmaRecomp has no analytics, ads, tracking or crash-reporting service, and no server of its own. It
reads no device ID, contacts or location. It goes online only for:

- **The update check:** asks GitHub for the latest release at startup and sends the app's version. Turn
  it off in **Settings → Launcher → Check for updates**.
- **Mod downloads:** from the links in the mod catalog, when you install mods.
- **Steam:** only after you sign in. The app signs in as "AtmaRecomp", connects directly to Valve, and
  keeps the sign-in in memory for the session. It is never saved.

As with any download, those services see your IP address. Saves, settings and logs stay on your device
unless you upload a Steam Cloud save or share a file yourself. **Report a problem** only saves a file: you
decide whether to send it. It stars out your folder names, your SD card's ID and anything made from your
Steam ID. A report you attach to GitHub is public, so you can open the zip first and see what is inside.

## Security

- **Signed releases.** From 0.5.1, releases carry AtmaRecomp's release certificate (SHA-256
  `36ea8a15076db900a11590c74f4e07ed015ff961c709b1c38548f4241f81a085`). The debug key that signed
  0.5.0 and older keeps only the app's data: once a device has 0.5.1, nothing signed with that
  key alone can replace it.
- **Updates.** **Update now** installs only an APK from this repository's latest stable release
  whose SHA-256 matches the one GitHub publishes, and Android also requires the same signer. Other
  apps can't send the launcher a false update status.
- **Connections.** Unencrypted connections are refused.
- **Mod code.** A patch to `FF6.exe` that changes code becomes native code in the game, so only
  Atma Weapon's own code patches (Defilter, Defilter + SaneUI, Auto-run with Sprint Shoes) are
  run, recognized by their SHA-256 in the launcher and by the code they write in the build. Any
  other patch that touches code is refused. Patches that change only data are allowed.
- **Mod files.** The SHA-256 of every downloaded or added mod file is recorded in the app's
  private storage and checked before the file is extracted or applied, so a file changed later
  (for example in a shared folder picked in Settings → Storage) is refused. The game reads private
  copies of its exe patches.
- **The game's files.** The game can only open files inside its own game folder: a path that
  leaves it is refused, even though the app has "All files access".
- **The game binaries.** `FF6.exe`, `msvcp120.dll` and `ftgl.dll` are checked against the 2015
  Steam release's SHA-1 every time the game is built; the build tools are pinned by SHA-256.
  Gradle and the app's libraries are checked against recorded SHA-256s when the APK is built.

Report security problems in a [GitHub issue](https://github.com/GeigeeTech/AtmaRecomp/issues).

## Known limitations

- FF6.exe normally runs at its own memory addresses. Where Android already uses them, the launcher
  asks for one more build, which puts the game's memory elsewhere; it takes about as long as the
  first build and is then kept.
- The build supports the 2015 Steam `FF6.exe` with the SHA-1 listed above.
- Device testing has covered one dual-screen Android handheld.
- Widescreen has been checked on town and dungeon maps. The world map, map edges and sprites at
  the sides are still being checked.
- The companion map shows your explored route. Floor plans are pending.
- The [Steam features](#steam-features-experimental) are experimental. QR code generation and local
  save validation have been tested; a full sign-in, download, achievement sync and Steam Cloud
  round trip have not.

## Credits and licenses

AtmaRecomp is licensed under the GNU General Public License v3.0. [Project license](LICENSE)

### Recompilation and runtime

- **pcrecomp** (MIT) provides the x86 lifter and Windows runtime. [Source](https://github.com/sp00nznet/pcrecomp)
- **FF7Recomp** (GPL-3.0) contributed pcrecomp patches, the on-device lift driver, and the design
  reference for the second screen and Steam workflows. [Source](https://github.com/bhuiyah/ff7-recomp-android)
- **nfsu2-recompiled** (MIT), **SDL2** (zlib), and **gl4es** (MIT) support the Android runtime.
  [nfsu2-recompiled](https://github.com/codepdbh/nfsu2-recompiled) · [SDL2](https://www.libsdl.org/) ·
  [gl4es](https://github.com/ptitSeb/gl4es)
- The on-device build kit includes **LLVM/Clang and LLD** (Apache-2.0 with LLVM exceptions),
  **CPython** (PSF License v2), **Capstone** (BSD-3-Clause), and **pefile** (MIT).
  [LLVM licensing](https://llvm.org/docs/DeveloperPolicy.html#new-llvm-project-license-framework) ·
  [CPython license](https://docs.python.org/3.14/license.html) · [Capstone](https://github.com/capstone-engine/capstone#license) ·
  [pefile license](https://github.com/erocarrera/pefile/blob/master/LICENSE)

### Steam, downloads, and archives

| Component | License | Use |
| --- | --- | --- |
| [JavaSteam](https://github.com/Longi94/JavaSteam/blob/master/LICENSE) | MIT | Local client library for Steam sign-in, downloads, achievements, and Cloud Saves |
| [ZXing](https://github.com/zxing/zxing/blob/master/LICENSE) | Apache-2.0 | Renders Steam Guard QR codes on the device |
| [Protocol Buffers](https://github.com/protocolbuffers/protobuf/blob/main/LICENSE) | BSD-3-Clause | Encodes Steam protocol messages |
| [OkHttp](https://github.com/square/okhttp), [Okio](https://github.com/square/okio), and [Ktor](https://github.com/ktorio/ktor/blob/main/LICENSE) | Apache-2.0 | Networking and I/O |
| [Kotlin](https://github.com/JetBrains/kotlin/blob/master/license/LICENSE.txt) and [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines/blob/master/LICENSE.txt) | Apache-2.0 | Runtime and asynchronous work for Steam libraries |
| [Bouncy Castle](https://www.bouncycastle.org/licence.html) | Bouncy Castle License (MIT-style) | Cryptography for Steam content |
| [zstd-jni](https://github.com/luben/zstd-jni/blob/master/LICENSE) | BSD-2-Clause | Decompresses Steam content |
| [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/), [Commons Lang](https://commons.apache.org/proper/commons-lang/), and [Commons IO](https://commons.apache.org/proper/commons-io/) | Apache-2.0 | Archive handling and utility classes |
| [XZ for Java](https://github.com/tukaani-project/xz-java/blob/v1.10/COPYING) | 0BSD | LZMA and LZMA2 decompression for mods and Steam content |

The Android module lists the pinned versions of the app's direct dependencies.
[Dependency declarations](android/app/build.gradle.kts)

### Game and mod credits

- **Atma Weapon 2026.2.2** supplies the mod catalog and preview artwork used by the launcher.
  Credit goes to Saftle, Nino, and HawkX for the installer, FireHawkX for the Nexus Mods release,
  and the artists, arrangers, and mod authors listed there. Mod archives are downloaded using the
  catalog's links. [Atma Weapon credits and permissions](https://www.nexusmods.com/finalfantasy6/mods/2?tab=description)
- **FFVI_Explore** and **FF6ModManager** are credited as part of the original PC modding workflow.
- **FINAL FANTASY VI** is © Square Enix.
