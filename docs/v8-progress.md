# V8.1: PortHub and Forge

The specification is the "PortHub + Forge SDK Consolidated engineering handoff" of 22 December 2026 (V8.1, sections 00 to 30). It
replaces the V8 infrastructure plan of 17 December. That plan's detail on stages, tasks, readiness, storage and library data still helps
where V8.1 is shorter; where they differ, V8.1 counts.

## Order (set 2026-12-22)

| Step | What | Comes from |
|---|---|---|
| 1. Gate 0, baseline | Finish the import audit (LF0) as part of a wider one: what exists, what's partial, what's missing. The blank GOG sign-in and the Android 10 crash (issue 5) were fixed in V7 Phase 1 (42533c5), so they aren't investigated again. | V8.1 sections 22 and 24, addendum LF0 |
| 2. Gate 1, foundations | Guest mode and a setup guide that can be skipped. Game identity and its migration. Provider contracts, device capabilities, runtime choice. Forge Vault. Lasting jobs. ARM32 regression tests. Local logs and crash recovery (FGE-025, 026). Release signing key and update safety. | Sections 03 to 08, 10, 11, 26; addendum LF1 to LF3; signing and channels from V7 Phase 9 |
| 3. Gate 2, first adapters | Wrap the existing runners. Bomb Rush Cyberfunk as a small pilot. Runner bridge and manual cloud saves. Storage list and rollback. Report screen, native crash details and queue (FGE-027, 030, 032, 033). Added 2026-12-23: GOG cloud saves (`docs/backlog.md`). Epic's are put off until later (2026-12-23). | Sections 12 to 14, 20, 27; addendum LF4 and LF5 |
| 4. Gate 3, expansion | A first trial of 64-bit Unity games (`docs/backlog.md`, issue 23). GameMaker, FNA, Linux ARM and native templates. Touch and mods as shared services. Community reports and Discover. The report gateway (FGE-028, 029, 031, then 034). Supporter Preview. Added 2026-12-23, to be decided: PortHub's own cloud saves for supporters (`docs/backlog.md`). | Sections 15 to 17, 28, 29; rest of V7 Phase 9 |
| 5. Port checks | The rest of V7 Phase 8: Set up and play tests per recipe, and moving Semi-auto and Manual games up. Also addendum LF6. | V7 appendices B and C, `recipe-migration.md` |
| 6. Legal review | Last, but licences are still checked before anything new ships. | Its own plan |

### What's put off, and what isn't
- **Put off:** going through the recipes one by one, new device Set ups of owned games, and raising setup levels.
- **Not put off:** fixing crashes people report, and the regression tests each gate needs on a few games that already work. Without
  those, a change to the shared code could break them unseen.

## How the import addendum fits
The addendum's work becomes Forge Vault (section 05); there is one import path, not two. V8.1 decides where the two differ:

| Subject | Addendum | V8.1, which counts |
|---|---|---|
| Unknown or changed files | Blocked unless a recipe allows them | Allowed when they're compatible, and shown as unknown |
| Exact hashes | On critical files of every trusted build | Only for patches that need an exact layout, and for downloaded files |
| Check levels | Verified, limited, incomplete, unsupported, unknown, unsafe | Quick, Recommended, Full integrity, Manual; the addendum's words describe the result |
| Signed list of trusted builds | First milestone | Only once a patch or full check needs it |

Unchanged from the addendum: originals are only read, imported programs are never run to inspect them, unsafe archives are refused, nothing
is uploaded, and a match says nothing about ownership.

## Needs a decision before it starts
- **Windows translation (FEX, Wine, DXVK):** V8.1 lists it as research. The standing rule is native ports first, with this shelved.
- **PortHub's own cloud saves:** whether to offer them, where saves are stored, what it costs, and what supporters get (`docs/backlog.md`).
- **Report gateway:** hosting, a GitHub App and a retention policy.
- **Hades I performance and mods:** on hold until asked for.
- **Supporter features and noncommercial licences:** some upstream projects don't allow them.
- **Weekly search for new ports:** no scheduled jobs until their cost is known.

## Status
| Part | State on 2026-12-22 |
|---|---|
| Gate 0 | Done 2026-12-22: the report is `v8-baseline.md`, with the faults found, status by section, migration map and backlog |
| Gate 1 | Started 2026-12-22: steps 1 to 7 of the backlog done, see below |
| Android 10 crash (issue 5) | Fixed in 42533c5, released; the issue is still open until someone confirms it |
| Blank GOG sign-in | Done in 42533c5: failures are explained, with Try again, Start fresh and browser steps |
| Skippable setup guide | Done: every page can be skipped and leads to Home, with or without an account |
| Crash capture | PortHub's own crashes and exit reasons are kept and shown; the Hades log is in its report. The shared log is in both kinds of report |
| Everything else | See `v8-baseline.md` |

## Next
Gate 1, step 8 of the backlog in `v8-baseline.md`: Forge Vault, starting with a local folder for the 76 recipes that take one, with a file check.

## Gate 1, steps 1 and 2 (2026-12-22)

**Changed**
- No screen needs an account any more (`StartScreen.kt`). Skip and "Not now" lead to Home, and the accounts screen always has Back and Done.
- An empty library says how to add games. Discover shows PortHub's own ports when it has never been online.
- PortHub asks for notifications when the first setup or download starts, not when it first opens.
- Picked files that need a copy get a safe name, and a second file of the same name is kept (`ImportedFiles.kt`). Removing a folder no
  longer keeps games of another folder whose name starts the same.
- Android 8: checking who signed an installed app no longer uses Android 9's fields.
- `acb-android` is marked unavailable, because its page is gone from GitHub.

**Verified**
- 280 unit tests. Lint has 9 errors left, none of them real Android 8 problems.
- Emulator, Android 16, clean install, no network: skip to Home, Library, Discover, accounts and back, and a restart.
- Emulator, no account: open and leave Steam's sign-in, add a console file through Android's picker, restart, remove it, install over
  the app, open the guide again.

**Not verified**
- Signing out of the last account, a sign-in that fails, and a setup from start to finish without an account.
- The new moment for the notification question.
- Android 8: there is no such device or emulator here.

**Known:** a file added while a scan is running isn't looked at until the next scan, because `Backups.rescan` returns at once then.

## Gate 1, step 3: shared log and crash reports (FGE-025, FGE-026; 2026-12-22)

**Changed**
- `diagnostics/Log.kt` replaces Android's `Log` everywhere in PortHub. Lines still go to Android's log, and also to small files in
  PortHub's private storage: at most 5 MB, seven days. Each line has its time, level, part of PortHub, and the job and run it belongs to.
  New code should use this `Log`, not `android.util.Log`.
- Jobs log their start, end and failure, and setups log each step.
- `diagnostics/ReportCleaner.kt` is the only place that decides what's private. It cleans log lines before they're written, and crash and
  game reports. It takes out sign-in tokens, cookies, what follows `?` in web addresses, email addresses, Steam ids, the names of
  signed-in accounts, network addresses and the player's own file paths. Paths in PortHub's folders stay.
- Crash reports end with PortHub's log from before the crash, and game reports with its log for that game.
- After two crashes in a row within 15 seconds of opening, PortHub shows the report and waits before it signs in and loads anything.
- Settings > About & diagnostics can copy the log.
- **Fixed:** a port list that was cut off while being saved (a flat battery, for example) crashed PortHub at every start until its data
  was cleared. It's downloaded again now, and saved so that it can't be cut off.

**Verified**
- 293 unit tests, among them a 256 KB line without spaces for each kind of pattern.
- Emulator, Android 16: two early crashes, the wait, recovery from the broken port list, a later crash, the copied log. The cleaner gives
  the same answers with Android's own pattern engine (`BridgeCheck -e clean`).

**Not verified**
- Android 10 and ARM32, which the plan asks for: there's no such device or emulator here.
- The log of a real setup, and a real game's log in a report.

**Left for Gate 2:** previewing a report and leaving parts of it out (FGE-030), and logs from the games' own apps (FGE-027).

## Gate 1, step 4: build on GitHub (2026-12-22)

`.github/workflows/build.yml` builds PortHub from a clean checkout and runs the unit tests and lint. It has no schedule, needs no secrets
and keeps the reports for 14 days, not the app. Lint only reports, because of its nine known errors.

Four tests are always skipped there, because they read game files or drivers that only the maintainer's computer has. The release build
there has no Hades runner. The app isn't started, so a crash at startup wouldn't be noticed.

## Gate 1, step 5: signing key and update checks (2026-12-22)

**Decided:** releases keep the current key. Its certificate's SHA-256 is in `tools/check_release.py`.

**Changed**
- Before PortHub updates itself, it compares the download with the checksum GitHub lists, and checks that it's PortHub, signed with the
  same key, and not older.
- An install that was confirmed is no longer cancelled after three minutes. PortHub also says when Play Protect stopped an install, where
  it used to say the player hadn't confirmed it.
- `tools/check_release.py` checks an APK before it's published: key, version, 64-bit only, Hades runner included.

**Verified:** the updater accepted a real build and refused one with another key, another app and a damaged file. It found, downloaded and
checked the published 0.4.2. Cancelling left nothing behind.

**Open: Play Protect blocks our published releases.** Tested on an Android 16 emulator on 2026-12-22, installing through the Files app:

| APK | Key | Play Protect |
| --- | --- | --- |
| Published 0.3.11, 0.4.0, 0.4.1, 0.4.2 | current | "Harmful app blocked" |
| 0.4.2, signed again (same contents) | current | asked for a scan, then "looks safe"; installed without a warning later |
| 0.4.2, signed again (same contents) | throwaway | asked for a scan, then "looks safe" |
| Empty test app | current | asked for a scan, then "looks safe" |

So neither the key nor the contents were enough to block a new file, and a new key wouldn't unblock the old ones. Google seems to have flagged
the published files themselves, for a reason it doesn't give. A new release may pass at first and be flagged later. "Install anyway" was
never pressed. Appeals need each APK's SHA-256: https://support.google.com/googleplay/android-developer/contact/protectappeals

## Gate 1, step 6: game ids (2026-12-22)

**Changed**
- `store/GameCopies.kt`: a game's id is its Steam app. A GOG or Epic copy gets the same id only when recipes tie its title to one app.
  Recipes alone don't decide it, because OpenXRay's covers three different games.
- The library's front list, Home and Discover show a game owned in several stores once. Each store's tab still shows its own copy. Manage
  game switches between copies, and PortHub remembers which.
- Favourites, last played, recently added and the chosen port count for all copies of a game.

**Differs from the backlog's migration:** nothing is moved. Everything stays saved per store copy and is joined when it's read, so there's
nothing to roll back and a wrong id can't lose anything. Setup records already hold the recipe, store copy, build, package and signer, so
they serve as the install records. Saves aren't joined.

**Verified:** 309 unit tests. On the Retroid, 89 entries became 83, with Darkwood shown once and switching between Steam and GOG. The Thor
has no duplicates and kept its 76.

**Not verified:** joined favourites and play times on a device (unit rules only), and Epic copies.

## Hades: runner update and FPS setting (2026-12-22)

- Hades' page offers "Update runner" when PortHub has a newer one. It takes the file list and sound libraries from the installed app, so
  nothing is downloaded. Before, players without the Steam download had to fetch about 8 GB again.
- On the Thor: the update kept the game files, and the FPS button works. In the menu, the 30 limit measured 30 frames a second, Auto, 60
  and 90 measured 60 (its screen is set to 60 Hz), and the choice survived a restart. Not tested: during a run, or on a 120 Hz screen.

## Gate 1, step 7: provider contracts (2026-12-22)

`providers/PortProvider.kt` is the common interface: which recipes a provider handles, its setup steps, and the work between the
download and opening the game. `Providers.of(recipe)` picks one, and Set up, the step list and "About this port" all use it.

- **Moved:** plain APK ports (`ApkProvider`) and Unity games (`UnityProvider`).
- **Wrapped unchanged:** the macOS, Hades and embedded kinds still run their old code through `host.legacy()`.
- **Not there yet:** inspect, validate, migrate and roll back as provider steps, and a version number per provider.
- **Tests:** `ProvidersTest` compares every recipe with the old rules, and runs the APK, Unity and wrapped providers against a fake host.
- **Fixed on the way:** the setup card said "waiting for you" while PortHub was waiting for Steam.

| Device | Test | Result |
|---|---|---|
| Retroid | FTL (plain port), Set up again | Downloaded, copied and opened to its menu. The port was already installed, so its install step didn't run |
| Thor | Stacklands (Unity), Set up again | Downloaded, built, replaced the old app (signed by an earlier PortHub install) and opened it; the save was kept. After its storage permission was allowed, the menu offered to continue the saved run |

## Gate 1, step 8: Forge Vault, local folders and zips (2026-12-22)

A game can be set up from the player's own copy instead of a store's download: "Use my own files" on step 1 of the game page. Games that
aren't in the library can be set up this way too, and those never get a store download. PortHub remembers the choice for each game.

**How it works** (package `vault`)
- `LocalCheck` finds the game in the picked folder (up to 3 folders down) and checks it before anything is copied: required files, the
  operating system of the build, the Unity version, and the title inside a GameMaker game. Another game or a wrong build is refused. If a few
  files are missing, it asks. An unknown version of the right game is allowed.
- `ZipArchive` reads a zip in place. It refuses unsafe paths, passwords and damaged files, and holds each file to the size the zip gives.
- `Vault` lists the files, checks the free space, and copies what the recipe needs with a SHA-256 for each file. The player's files are only
  read. A copy that was cut off carries on.
- After that, setup is the same as for a download. A plain port gets the copied files moved, so they take their space once.
- `BuildRequest.local` keeps local files and store files apart: neither passes for the other.

**Which recipes:** those that need game files and name at least one required file. Hades (it has its own signed list) and console games
(Backups) are left out. So are the recipes without any required file, because a wrong folder couldn't be told from the right one.

**Not there yet:** a list of trusted builds to compare hashes with, so files aren't labelled verified or unknown; GOG installers and other
archive kinds.

**Tested** (337 unit tests, plus every recipe against every game in a real Steam library: no wrong game was accepted)

| Device | Test | Result |
|---|---|---|
| Retroid | FTL, a folder without the game | Refused; the installed game wasn't touched |
| Retroid | FTL, the folder around the game | Found, copied with the right hash and opened to its menu. The original is unchanged and no second copy was left |
| Retroid | FTL, a zip | The same |
| Thor | FTL, first install, two folders down | The port was installed and the file copied with the right hash. The port then waits for "All files access" |
| Thor | A game that isn't owned, wrong folder | Refused with the missing file's name, and no store download was started |
| Retroid | Slime Rancher (Unity, 1.2 GB, 596 files), the folder around the game, on the SD card | Found, copied, built and played. PortHub asks before replacing a store download |
| Retroid | The same, PortHub stopped during the copy | Carries on. It first copied everything again, because the list of copied files was only saved at the end. Now saved during the copy: the 12 finished files were kept |

**Not tested on a device:** the question about missing files, and a complete setup of a game that isn't owned.

**Slime Rancher (2026-12-22):** requested by a player, new recipe `slime-rancher-unity`, the first Unity 2019.4 game. Notes in
`tools/unity-runner/README.md`, test in `docs/recipe-migration.md`. Slime Rancher 2 (the maintainer's Epic copy) is
parked: on the Thor it signs in and loads the ranch, but with a black 3D view, about 3 fps, and Android stops it for using 4.6 GB.

### Also done on 2026-12-22, on request

**What's new and release notes.** After an update, however it was installed, PortHub shows the notes of every version since the one the
player had (`AppUpdater.showWhatsNewIfUpdated`, `ui/WhatsNew.kt`). Settings > Updates opens them again. Notes were shown as raw Markdown
there; `ui/Markdown.kt` formats headings, lists, bold, italic, code and web links. With automatic checks off, nothing is fetched by itself.
Checked on the Retroid: after an update, from 0.4.0 to 0.4.2, scrolling with the D-pad, and the card with a newer version. Not checked:
offline, and a new install.

**Save uploads for Megabonk and Hades.** Megabonk has `upload` on. Hades keeps its saves in its own storage, so PortHub syncs a copy: the
runner exports it, `SaveSync` compares it, and what comes from the cloud goes back through the runner's own import before it counts as synced
(`SaveSync.deliver`). Hades now has the same panel as the others, with backups and zips. The runner didn't change.
- Checked: unit tests with a made-up cloud, also with the game refusing a save and a hand-over cut off halfway. Retroid, Megabonk: the
  comparison names the right side, and Cancel leaves both alone. Thor, Hades: a zip with the Retroid's
  save was imported into a game without saves and read back identical (SHA-1), and the comparison shows both dates. Cancel changes nothing.
- Real uploads (2026-12-22): the maintainer sent Megabonk's save from the Retroid and Hades' from the Thor. Steam synced both to a PC, and
  the files there are identical to the devices' (SHA-1).
- Not checked: opening those saves in the PC games, and a real download into Hades through the new path.
- Hades saves can only be reached by the PortHub that built the game. A Hades from a test PortHub needs that one's own export.

### Step 9: lasting jobs (2026-12-23)

- **Queue** (`work/Turns.kt`, `work/Downloads.kt`): one game downloads at a time, or two or three (Settings > Storage & downloads). Builds
  take turns too. Waiting setups go in the order they were asked for, also after a restart.
- **Carrying on** (`Actions.carryOn`): a setup that was waiting or downloading when PortHub was closed or killed starts again by itself,
  at most three times. One cut off later on still waits for the player.
- **Pause** on the game page, in Activity and in the notification. A paused setup stays paused after a restart; finished files are kept.
- **Network and battery** (`work/Hold.kt`): "Download games on Wi-Fi only" is on by default, "Use mobile data this time" overrides it.
  Downloads also wait without a connection, and at 10% battery when not charging.
- **Space** (`work/Space.kt`): checked against what's still missing and what other downloads will take. PortHub asks before going on.
- **Changed:** a finished game isn't opened by itself while other setups are running.

**Install dialogs** (`SystemDialogs.kt`, `ui/SystemDialogHelper.kt`). A player's Samsung reached Celeste's install and showed no dialog.
Android ignores a dialog opened by an app that isn't on screen, and PortHub opened it from a receiver, whether it was on screen or not. Now
PortHub's screen opens it. In the background a notification asks the player back. When nothing came of it, PortHub offers it again, the
second time by another route, with a link to the setting and a note on Samsung's Auto Blocker. Waiting time only counts while PortHub is on
screen. Uninstall dialogs go the same way. "Confirm the install" was also shown while a big app was
still being copied to Android and while the download was deleted afterwards (a minute for Celeste on an SD card); both now say so. Reports now say what a setup is waiting for. The cause on that phone isn't confirmed.

**Freezes at start.** The library compared every game with every recipe on the main thread, cleaning up each title again every time, and did so
for every change of the library. With thousands of Steam games PortHub froze for 6 seconds, four times per start; 0.4.2 has the same code.
Titles are now prepared once and looked up (`Catalog.normalize`, `CatalogIndex`, `RecipeRepository`). Thor: first picture after 0.56 s
instead of 6.1 s, no freezes logged. A unit test compares the lookup with the old comparison for every port in the sample catalog.

**Tested on the Retroid** with Celeste and Cobalt Core: queue and order, PortHub crashed and updated during a download, metered Wi-Fi, "Use mobile
data this time", Wi-Fi off and on, pause with the next game taking over, finished files reused, the install asked for while PortHub was in
the background, the dialog declined and tapped away, "Show it again", and two installs waiting at once, one dialog after the other.

**Not tested on a device:** the space question, waiting for the battery, two or three downloads at once, "nothing was shown" with the second
route, the new copying and finishing messages, and Samsung.

### Step 10: runtime choice (2026-12-23)

- **Choosing** (`device/Runtimes.kt`): a Unity recipe can list other players besides its own (`unity.others`), such as a 64-bit one. PortHub
  takes the first this device can run: the player's choice, the recipe's own, then the others in order. One marked `experimental` is only
  used when asked for. Each option says why it can't run here. The app's name and saves stay the same, and what was tested with the
  recipe's own player isn't claimed for another.
- **No recipe listed another player at that point**, so no game ran on anything new, and there was no setting to pick one. The first is the 64-bit
  Bomb Rush Cyberfunk trial (Gate 2), which also has to bring that setting and rebuild the app when the choice changes.
- **No mixed apps** (`ports/NativeLibs.kt`): every native library is checked for its CPU type while a Unity game's app is built, and a wrong one
  stops the build.
- **Shown:** the Compatibility page and the report say what a game runs on ("Unity 2022.3.4f1, 32-bit"). Reports also say whether the device
  runs 32-bit apps and what the installed app runs as. On devices without 32-bit apps the reason is now in plain words.
- **Tests** (`RuntimesTest`) for the 32-bit games, seven since Slime Rancher: package, data folder, engine version and hash, saves folder and
  Steam id are pinned; all libraries are 32-bit; which devices they run on.
- **On devices:** `python tools/check_unity_games.py <adb serial>` starts each installed 32-bit game and checks its process, crashes and picture.
  Passed for Enter the Gungeon, Darkwood and Slime Rancher (Retroid), Stacklands and Bomb Rush Cyberfunk (Thor), all at their menu or
  intro. Those apps were built by earlier versions. Not installed, so not started: Ori and Risk of Rain 2. No game was built again with the
  new library check, but every library in the seven Unity games installed there (also Megabonk and TUNIC, 64-bit) passes its rule. No device
  without 32-bit apps was tried.

Gate 1 is done.

## Gate 2: adapters

### Step 1: every kind of port has a provider (2026-12-23)

- **Moved out of `Actions.kt`:** the setups of macOS games (`MacProvider`), Hades (`HadesProvider`) and ports with the game built in
  (`EmbedProvider`, Celeste). The fallback for kinds without a provider is gone.
- **New in the interface:** `ready` (can this be set up here, and are the files already known to be right), `buildAgain`, `mustOpen` and
  `downloading`. What a provider may touch is in small sets of tools (`MacTools`, `HadesTools`, `EmbedTools`, `UnityTools`), so tests run the
  whole order of a setup without a device.
- **Changed:** Build again on a Mac game now goes the same way as on a Unity game: it checks the device and that the game isn't open, waits for
  its turn, and is kept in the journal.
- **Messages** no longer count steps themselves. A card could say "Step 3 of 4" and "Step 2 of 2" at once.
- **Still outside:** Hades' runner update, cloud saves and start check are in `Actions.kt`.

### Bomb Rush Cyberfunk, 64-bit: what was found (2026-12-23)

Unity's Android package has Mono for `armeabi-v7a` only. That was checked in five packages: 2019.4.29, 2021.3.20, 2021.3.30, 2021.3.45
and Loddlenaut's. 64-bit exists only as IL2CPP. So the plan's first idea, 64-bit Mono through today's setup, can't be done with Unity's files.
That leaves turning the game's C# into C++ with Unity's IL2CPP on a PC, or giving the 64-bit player a Mono of our own. The second is on the
docket for all the 32-bit games: see "64-bit versions of the Unity games" in `docs/backlog.md`. Decided 2026-12-23: it has to be solved at some
point, because newer phones only run 64-bit apps.

### Step 2: what takes space, and going back to the previous version (2026-12-23)

- **One list** (Settings, Storage & downloads): each game's app, previous version, download, game files and saves, biggest first, then PortHub's
  build tools, temporary files, drivers, imported console files and own data. A game opens its page, whose Storage tab says the same. Folders of
  games that aren't in the library now are listed too (`store/StorageUse.kt`, `Actions.storageUse`).
- **Can be cleared there:** build tools and temporary files. Never saves. An app that's built but not installed yet is left alone.
- **Not counted:** what a game keeps in its own app storage, which only Android can see. Ports that save among the game's own files have those
  counted as game files. An SD card that's busy with a download answers slowly (about 30 seconds), so downloads are added to the list last.
- **Previous version** (`ports/PreviousApps.kt`): when PortHub installs a newly built game app, it keeps the one it replaces, one per game, if
  the device has twice the app's size and 3 GB free. The Storage tab puts it back or deletes it. The one it replaces is kept in turn.
- **How going back works:** Android refuses an older version number, so the kept app is signed again with the current one. Its hash is checked,
  the game has to be closed, and the saves are copied to the game's save backups first. A version made for other game files than the ones in
  place now isn't offered; when that isn't known, the dialog says so.
- **Covers** games whose app PortHub builds: Unity and Mac. Not Celeste and Hades, whose saves are inside the app, nor ports by others, which
  PortHub can't sign.
- **Also fixed:** an app that was built but not confirmed was meant to survive a restart of PortHub, but its folder was emptied at every start.
- **Tests:** `PreviousAppsTest`, `StorageUseTest`.
- **On the Retroid, with Slime Rancher (1.1 GB):** rebuilt, the old app kept, refused while the game was open, declined in Android's dialog
  (nothing lost), then put back in under a minute; the game starts and has its save.
- **Not done:** release channels and signed release data (both need the release pipeline), a storage choice per game, and picking among more than
  one older version.
- **Step 1's providers on the Retroid:** Slime Rancher (Unity) built and started. Celeste went through to the end and its title screen runs at 60
  fps. Hades II (Mac) was downloaded, put in place, built and installed; its first start waits for the player to allow file access, so the game
  itself wasn't seen running. Hades wasn't set up again: there isn't room next to Hades II.
- **Also fixed:** the free space in the menu was read once and stayed the same while gigabytes were written.

**Hades II on the Retroid (2026-12-23):** with file access allowed, the app from the new provider reaches its main menu at 60 fps. Not played further.

### UI-003: where a game's saves stand (2026-12-23)

- **Shown without opening anything:** on every installed store game in the library (icon and words), at the top of its page, and in the page's
  Steam Cloud row with the time of the last sync. Also in the saves panel and in Settings, Saves (`saves/SaveStatus.kt`, `Actions.saveStatus`).
- **What it can say:** synced; only here; not synced; changes not synced; newer in the cloud; save conflict; sync cut off; can't sync, and why;
  signed out of Steam; no file access. Save slots that Steam has no file for are counted ("1 save file is only on this device").
- **What it's based on:** the saves' own hashes against the last finished sync. The library knows only this device's side. Opening a game's page also
  asks Steam for its list of files (read only, at most every two minutes), which is how a newer cloud save or a conflict shows. The library
  then remembers that until PortHub closes or a sync starts.
- **Last synced** is the last sync that finished. An upload that only partly arrived counted as one before.
- **Conflicts** keep their chooser; the panel's main button now says "Choose which save to keep".
- **Still manual.** UI-003 also asks for automatic sync. The plan rules that out ("no scheduled, launch, exit, resume or automatic background
  uploads"), and the user chose to stick with the plan.
- **Limits:** Hades keeps its saves to itself, so its changes only show during a sync. When a port's save folder also holds the game's files
  (Risk of Rain 2), "only here" can't be told from "not synced" before the first sync.
- **Seen on the Retroid:** synced (Megabonk), only here (Darkwood), not synced (Cobalt Core), changes not synced and conflict (Enter the Gungeon),
  conflict (Slime Rancher), can't sync (Celeste and others). The chooser was cancelled; no save changed. Tests: `SaveStatusTest`.
  Not seen on a device: newer in the cloud, cut off, signed out, a phone held upright.

### Step 3: report screen and queue (FGE-030, FGE-033; 2026-12-23)

- **Nothing leaves PortHub by itself.** "Report a problem" shows a report first: an optional description, a switch for each part (device, settings
  and state, PortHub's log, the game's log), its size, and "Read the whole report", which is exactly the text that gets shared. The parts
  marked "Always included" are what it's about and, after a crash, the crash itself (`diagnostics/Reports.kt`, `ui/ReportUi.kt`).
- **What to do with it:** open a GitHub issue (after a page that says issues are public and copies may stay; the start of the report is filled in and
  the whole one is copied), share it as a text file, copy it, or save it in `PortHub/Reports`.
- **Where it is:** a game's menu, its Advanced settings, under a setup that stopped, after a PortHub crash, and Settings, About & diagnostics, which also
  covers PortHub itself. It replaces "Share diagnostics" and "Export report", which wrote a file without showing it.
- **Kept reports:** each one shared, copied, saved or taken to GitHub stays in PortHub's private storage for 7 days, at most 20, and can be opened
  again or deleted in About & diagnostics.
- **The queue is ready, but sending is off.** There is no server and no `ReportSender`, so nothing calls `ReportQueue.send`. The rules are in place and
  tested: nothing goes without the player's yes for that report, growing waits after a failure, the server's own wait is honoured, one id per report,
  and "sent" only after the server says so. The gateway is Gate 3 and needs the user's OK first.
- **Tests:** `ReportsTest`; the full suite passes.
- **Seen on the Retroid:** a report for Enter the Gungeon, its game log left out, reading, saving, Android's share sheet, the GitHub page opening in
  the browser with the report copied (nothing posted), a forced PortHub crash and its report, a kept report opened and deleted.
- **Not seen on a device:** the filled-in GitHub form (only the address was seen, before the page loaded), a file received by another app, typing a
  description, the D-pad, the link under a stopped setup, start-up waiting for a report after repeated crashes, a phone held upright.
- **Not part of this step:** diagnostics from the runners (FGE-027) and native crash details (FGE-032); step 5 has them.

### Step 4: saves in the shared bridge (2026-12-23)

- **What it does:** a game's app that PortHub built hands over its saves itself (`saves`, `exportSaves`, `importSaves`; `docs/port-bridge.md`). It refuses
  while the game is open, takes only paths inside the save folder, checks new saves before touching old ones, and puts in all or none. A change
  that's cut off is undone before the game starts (`tools/bridge/.../SaveStore.java`).
- **Who uses it:** Unity games whose recipe has a save folder of its own. PortHub's sync, import, export and restored backups go through it. Apps built
  before this keep working the old way, with PortHub reading the folder itself, until they're built again. Risk of Rain 2 stays that way,
  because its save folder is the game's folder.
- **Why, when PortHub can read those folders anyway:** the game itself now guards its saves, and later ports that keep saves in their own storage
  can use the same calls.
- **Fault found and fixed:** Hades' saves were copied before the "which save?" question. Playing before answering could lose what was played since.
  PortHub now compares again after the answer and stops if anything changed, for Hades and for the bridge.
- **Hades** keeps its older provider. **Hades II** has no sync: its runner doesn't keep saves between runs yet. Steam lists them as
  `%WinSavedGames%Hades II/Profile*.sav`, on a Mac in `Supergiant Games/Hades II`, for when it does.
- **Tests:** `SaveStoreTest` (paths, damaged and changed files, a failure halfway, a cut-off change), `SaveSyncTest`; the full suite passes.
- **On the Retroid, Slime Rancher:** export with the old app and with the rebuilt one gave the same contents. A save changed while the question was
  open: refused, nothing changed. A download of six files from Steam arrived with their dates, the replaced file was backed up, the
  rebuilt game lists the saves, and syncing is locked while it's open. The cloud wasn't changed.
- **Not seen on a device:** an upload or a restored backup through the bridge, the new check for Hades, a cut-off change, Android 10, other games.
- **Added to the plan, on request:** GOG's cloud saves next, then Epic's, and PortHub's own cloud saves for supporters as an idea to decide
  (`docs/backlog.md`).

### Step 5: what the games' apps know about a crash (FGE-027, FGE-032; 2026-12-23)

- **In the game's app** (`tools/bridge/.../Runs.java`, Unity and macOS runners): it notes its last five starts and what they started with, keeps the last Java
  crash, and passes on Android's own record of why it closed (Android 11 and later). PortHub asks over the bridge (`diagnostics`), only when a report is made.
- **In the report:** a new part, "How the game closed": the last three runs, why each ended and the memory it used, then the crash or, for a hang, what the
  main thread was doing. It comes right after "About", because a GitHub link only holds the start of a report.
- **The right log:** a Unity game's log was replaced at each start, so opening the game again lost the one that mattered. The run before is now kept as
  `previous-run.log`, and the report takes the log of the run that crashed. A log stops at 4 MB and keeps its end.
- **Native crashes** (`diagnostics/NativeCrash.kt`): reads Android's crash file, which is binary since Android 12, and only its signal, message, thread name and calls,
  because the file also holds memory. Older Androids: from Android's crash log.
- **Fault found and fixed:** PortHub's own native crash reports showed that binary file as text. They have the calls now.
- **Source lines:** `tools/symbolize.py`. Our own libraries had no build ids, so their build scripts now add them; it counts from each library's next build.
- **Unity catches native crashes itself** and ends in a Java error that has the signal and calls in it (seen with 2019.4). So Android calls those Java crashes.
- **Tests:** `GameRunsTest`; the full suite passes.
- **On the Retroid, Slime Rancher (32-bit):** a forced Java crash, a forced native crash with the game opened again after it, and a forced hang each gave the
  right run, reason and log. A forced native crash of PortHub gave its calls. The crashes came from a temporary build that isn't in the repository.
- **Not seen on a device:** Android 10 and 11, the macOS runner, a 64-bit game, a game closed for memory, a log reaching 4 MB.
- **Games built earlier** need building again for this. Until then their reports are as before.
- **Not built:** a card on the game's page after a crash in the middle of play. Only a failed start shows one.

### Step 6: GOG cloud saves (2026-12-23)

- **What it does:** a GOG game's page, its saves panel and its Saves settings now work as they do for Steam, with GOG Cloud. The same engine
  (`SaveSync`): only when the player asks, a comparison with the last sync, a choice on conflict, backups, nothing deleted in the cloud.
- **How** (`gog/GogCloudSaves.kt`, known from heroic-gogdl): the player's GOG sign-in is exchanged for a token for that game, kept in memory only. GOG's
  own settings for the game say where a PC keeps its saves, and that is matched with the recipe's folder.
- **Comparing:** GOG lists the MD5 of the gzipped file, which differs between programs for the same save. PortHub looks into each file once and
  remembers its content by that MD5. So opening a game's page may download its cloud saves once; they aren't put in the save folder.
- **Sending is off by default** (`saves.gogUpload`), and on for Darkwood only, the one game tested.
- **New files can be sent to GOG**, unlike to Steam: their names there follow from the save folder. So a first upload into an empty cloud works, and a
  new save slot goes along with the next upload. A cloud that had saves and is empty now is not filled again unasked.
- **The cloud is named after its store** in every text. The last sync is kept per store, account, game and port, so a Steam and a GOG copy of one
  game never count as each other's.
- **Tests:** `GogCloudSavesTest` against a stand-in for GOG's server (download, send, dates, another program's gzip, damage, a refused token);
  the full suite passes.
- **On the Retroid, with the maintainer's GOG account:** GOG gave a token for Darkwood and for Enter the Gungeon and listed no files for either. Sync now
  and Download say so and changed nothing on the device. The GOG sign-in still works afterwards. Steam's panel is as before (Slime Rancher).
- **A real upload and download, with the maintainer's OK (Darkwood test save, 2026-12-23):** six files (22 MB, about 5 MB packed) went into the empty GOG
  cloud in 15 seconds and were read back from it with the same contents. One was then taken off the device; Sync now brought it back with its
  contents and date, and all six matched the copy on the PC.
- **Still to check before a release:** that GOG Galaxy on a PC takes the uploaded save and Darkwood loads it.
- **Not seen for real:** a conflict, replacing a file that's already in GOG's cloud, the other five mapped games, being signed out of GOG.

### Hades through the new provider (2026-12-23)

- **Set up on the Retroid** from nothing, with the Hades II test install removed for room: the space warning came first and was right (7.9 GB needed,
  7.0 free) and the setup carried on from the same button afterwards. Download of 4 GB, build and install in about eight minutes; then the game
  prepared its files and ran its menu at 60 fps.
- **Saves:** Download from Steam put the maintainer's save in the fresh install, and the game lists it in slot 1 (33 escape attempts). It wasn't
  played, and nothing was sent.
- **Still not seen for Hades:** the check that stops a sync when the game was played meanwhile (unit tests only).

Gate 2 is done, but for Epic's cloud saves, which are put off until later.

## Gate 3: expansion

### 64-bit Unity games: before the trial (2026-12-23)

The engine files of both 2021.3.30 players were compared on the PC: the 64-bit one calls the same engine functions, so games can probably keep their
own. Details and what's left to find out are in `docs/backlog.md`.

### 64-bit Unity games, step 1: Mono runs (2026-12-23)

- **Built:** Unity's own Mono (2021.3) for arm64, from its public source, with the NDK we already use. 4.4 MB. Script and versions are in
  `tools/unity-runner/mono64`; a second build from nothing with that script gave a library that passes the same test.
- **Tested on the Retroid** from adb's shell (not yet inside an app), with the `mscorlib` Darkwood ships: 15 checks, all passed. They cover engine-style
  calls with structs by reference and by value and with 18 arguments, exceptions from both sides, callbacks from C, threads, finalizers, reflection and LINQ.
- **Speed** against Unity's 32-bit Mono, same program, three runs each. Best times:

| | 32-bit | 64-bit |
|---|---|---|
| Arithmetic | 339 ms | 183 ms |
| Vectors (structs) | 708 ms | 618 ms |
| Virtual calls, lists | 69 ms | 57 ms |
| Dictionary, strings | 346 ms | 137 ms |
| Allocation | 1341 ms | 348 ms |
| Calls into the engine | 590 ms | 250 ms |

- **Still missing:** `libmono-native`, the helper `mscorlib` uses for files and for turning numbers into text. Part of its source is in `mono/corefx`. The
  test used a small stand-in.
- **Not known yet:** whether Unity's 64-bit engine starts on this. That's step 2, and the one that decides the trial.

### 64-bit Unity games, step 2: Darkwood plays (2026-12-23)

- **The route works.** Unity's own 64-bit player starts on our Mono and runs Darkwood's own C# files. The process is 64-bit (`app_process64`).
  Checked on the Retroid in a separate test app: brightness screen, main menu, new game, world generation, intro video, first room, pad prompts.
  60 fps in the menu and the first room; the counter fell to 0.5 while the world was made (the 32-bit version wasn't timed next to it). About 1.4 GB of memory in the first room.
- **What it took:** of the 229 functions the engine looks up, 138 are the same function under another name and 91 are short pieces of our own. Two
  fixes after the first start: threads Mono doesn't know, and engine functions registered before Mono is up.
- **`libmono-native`** is built too, from `mono/corefx`.
- **Not checked:** sound by ear (the engine opens its output), saving and loading, longer play, controls beyond a few buttons, errors in the game's code
  (Mono's signal handling next to the engine's), speed in heavy scenes, other games and engine versions, a device that runs only 64-bit apps.
- **Left out on purpose for now:** stack frames for the debugger, memory snapshots, `Monitor` waits from the engine, `libMonoPosixHelper`.

### 64-bit Unity games, step 3: Darkwood next to the 32-bit version (2026-12-23)

Both versions were installed side by side on the Retroid with a copy of the same save, and walked the same path in the hideout.

| | 32-bit | 64-bit |
|---|---|---|
| Loading a save (two each) | 43 s, 45 s | 21 s, 22 s |
| Frame rate, standing and walking | 60 fps | 60 fps |
| Frames over 34 ms while walking | 2 of 944 | 0 of 948 |
| Memory in the hideout (PSS) | about 960 MB | about 1210 MB |

- **Saves:** the 64-bit version loads a save from the 32-bit one, saves a new game itself and loads it again after being stopped. The 32-bit version
  loads that save too.
- **Errors in the game's code:** the test program, with new checks, passes inside the running game: 8000 null references caught on four threads, bad
  casts, wrong array positions, very deep recursion, stack traces. So Mono's signal handling and the engine's get along.
- **Controls:** stick, A, Start, touch in the menus, using a lamp and the oven. Leaving to the home screen and coming back works.
- **Sound:** Android measures real sound from the game, about as loud as from the 32-bit version. Nobody has listened to it yet.
- **Not checked:** sound by ear, long play, fights and nights, outdoors far from the hideout, other games and engine versions, a device that runs only 64-bit apps.
- **Next:** let PortHub build it, listed as Darkwood's second player.

### 64-bit Darkwood in PortHub (2026-12-23)

- **Built in:** PortHub ships our 64-bit Mono (5 MB) and can build Darkwood with either player from the same Unity download. Devices that only run
  64-bit apps get the 64-bit one by themselves; others keep the 32-bit one, with a choice under Settings, Advanced, "Runs on".
- **Checked:** unit tests pass, and the choice shows on the Retroid.
- **Set up on the Retroid:** switching to 64-bit downloaded the game, built and installed the app. It starts as arm64, reaches the menu at 60 fps and
  lists the save that was there.
- **Both ways:** the save loads and plays in the 64-bit build at 60 fps. Switched back to 32-bit, the same save opens there too, and its file didn't
  change. The entry is marked `verified`.
- **Not checked with this build:** a device that only runs 64-bit apps, sound by ear, long play.

### 64-bit Bomb Rush Cyberfunk and Slime Rancher (2026-12-23)

- **Bomb Rush Cyberfunk** (Unity 2021.3.20) needed nothing new. Set up on the Retroid, then a new game: menus, pad, story scenes and the first room
  work. It ran at exactly 30 fps with the graphics chip 31% busy: Android's Unity players stop at 30 unless told otherwise, and this recipe never
  said so, for 32-bit either. With `frameRate: 60` it holds 60 fps in the same story scenes (worst frame 17 ms, graphics chip 71% busy). Its entry isn't
  marked `verified`: no game has been saved in it yet, the city hasn't been reached, and 32-bit hasn't been tried at 60.
- **Slime Rancher** is the first game on another engine version (Unity 2019.4.29). The same Mono runs it, with the class libraries of Unity 2021.3.20
  in place of its own, because our Mono needs its matching `mscorlib`. The bridge got the two calls that only 2019.4 makes, and looks up the two
  private fields that the newer class libraries renamed. A save loads and plays at 60 fps, walking included (worst frame 33 ms). It takes 2.4 GB of
  memory, which stayed the same over 45 seconds; the 32-bit version's wasn't measured. Saving, quitting and loading again work. Marked `verified`.
- **`libMonoPosixHelper.so`** is built and shipped (`GZipStream`, `DeflateStream`). The test program has a check for it, and all its checks pass.
- **Space:** Slime Rancher's first try stopped with "No space left on device" with 3 GB free, because a build kept three copies of the game at once.
  It now deletes the converted copy before signing, and says how much it needs before it starts writing.
- **A game that looked open but wasn't:** Qualcomm devices start an empty process for apps that are used often. PortHub took that for an open game and
  refused to set it up or sync its saves. The bridge now also looks for a window. Games set up earlier get this when they're set up again.
- **Once:** Bomb Rush Cyberfunk logged "Archive file was modified while it was opened" for its sounds, on its first start after Set up, with storage
  full. It didn't come back. The cause below doesn't show on the Retroid, so this one is unexplained.

### 64-bit Risk of Rain 2 (2026-12-23)
- **Plays on the Thor** (Unity 2021.3.45, nothing new needed in the bridge). Set up took 16 minutes. Intro, menus, pad, fights, dying, the results
  screen and the pause menu work. 55 to 60 fps walking and under attack in two stages, 3.8 GB of memory. The game records a run in its profile and
  loads the profile on the next start. Marked `verified`. The 32-bit version hasn't been measured on the Thor.
- **Fixed: bundles refused on the first start after Set up.** All 1328 converted bundles gave "Archive file was modified while it was opened",
  thousands of times. The engine notes a file's time when it opens it and compares later. The converter replaces files by renaming a new one
  over the old. On the Thor (Android 13, FUSE passthrough) shared storage then shows the new file's time until the file is first read, and the old
  file's time from then on. Small test files on the Thor do the same every time; on the Retroid they don't. PortHub now sets the times after converting: no errors on
  the first start of a fresh conversion. This could have hit any game with converted bundles, 32-bit too. A game set up earlier is over it after
  each bundle has been read once.
- **Touch:** in this game's menus a tap only moves the pointer, and a second tap on the same spot presses.
- **Not checked:** sound by ear (Android measures sound), long play, later stages, a device that only runs 64-bit apps, 8 GB devices or smaller.

### 64-bit Stacklands (2026-12-23)
- **First game on Unity 2022.3** (2022.3.4). Its class libraries ask for the Mono version we already build, so the same Mono runs it with the game's
  own libraries. The engine (compared with 2022.3.22's) looks up two functions that 2021.3 doesn't: `il2cpp_custom_attrs_from_field` and
  `il2cpp_type_get_reflection_name`. Both are in the bridge now; nothing else was needed.
- **Plays on the Thor.** Switching took two minutes. A save from the 32-bit version loads; dragging cards, the touch mod's three buttons, the pad
  and the menus work; saving, restarting and loading again too. 0.9 GB of memory in both versions. Marked `verified`.
- **60 fps:** the 32-bit version ran at 30 with little to do, because the recipe set no `frameRate`. With 60 set, the 64-bit version holds 60 in the
  menu and in a run. The 32-bit version hasn't been run at 60.
- **Not checked:** sound by ear (Android measures quiet sound), long play, a device that only runs 64-bit apps.

### 64-bit Enter the Gungeon (2026-12-23)
- **First game on Unity 2017.4** (2017.4.27f1), whose own Mono is the old C# version. Everything its 64 C# files use from the class libraries also
  exists in 2021.3's, so our Mono runs it with those. The engine looks up one function the others don't, `il2cpp_thread_get_name`, and never calls it.
- **Engine patches:** 11 one-instruction changes to the arm64 engine (`Prep.cs`, `Libunity64Patches`), the twins of the 32-bit ones: Vulkan, files
  built for Linux, no wait for texture uploads, gamepad buttons that aren't keyboard keys. Threaded rendering needs none here. `libunityprep.so` rebuilt by CI.
- **Fixed: characters half loaded.** The game's PlayMaker loads actions on two threads through shared dictionaries. Newer class libraries notice and throw,
  and 47 to 1354 errors followed on four starts of four. The patcher now lets one set of actions load at a time: no errors in six starts. The 32-bit
  version gets the same change when it's next set up; it hasn't been run with it.
- **Also:** the game's type scan skips types that need `MovieTexture`, which Unity doesn't have on Android.
- **Plays on the Retroid.** The save from the 32-bit version loads, a run starts, fights, pause, going back to the Breach and dialogue work with the pad.
  59.7 fps in a fight (one frame of 826 over 34 ms), 0.88 GB of memory. The save written there loads on the next start. Marked `verified`.
- **Not checked:** sound by ear (Android measures quiet sound), later floors and bosses, touch, long play, a device that only runs 64-bit apps.

### GameMaker: which games a runner can play (2026-12-23)
- **Two kinds.** A GameMaker game is either bytecode in its `data.win` (VM), which our Butterscotch build can play, or compiled into its own program
  (YYC), which no runner can. PortHub now reads which it is, from the parts listed in the file (`GameMakerFile`), along with its name and format.
- **Checked before anything is set up.** Recipes for the runner say so (`gameMakerRunner`). A copy that's compiled is refused with the reason, whether
  it was downloaded or picked by the player. So if a game switches to a compiled build in an update, its setup says that instead of a black screen.
- **`tools/gamemaker_check.py`** does the same on a PC and lists the functions a game names that the runner doesn't have. It also names the native
  libraries of the game's extensions. The version it shows is the oldest it can be: GameMakers after 2.0 often still write 2.0.
- **Of the 19 owned games on the PC, 6 are bytecode and 13 compiled,** the same split as found by hand on 2026-12-10. The app's reader and the PC tool agree
  on all 19. The runner has every function Void War's demo names. MINDWAVE's demo names 77 of GameMaker's own that it lacks.
- **Fixed: Boneraiser Minions couldn't be set up.** Its update of 2026-12-22 moved to a newer GameMaker, which names sound files after their group
  (`AG_Music.dat`), and the recipe still asked for `audiogroup1.dat`. The runner reads the new names already.
- **Picked folders and zips** are read forwards in one go now. Each small read used to start from the beginning of the file.
- **Licence:** Butterscotch is AGPL-3.0. It stays an app of its own, built from our public fork, so PortHub's code isn't part of it.
- **Seen on the Retroid:** a copy altered to look compiled was refused in a few seconds; one-tap Set up of the updated Boneraiser Minions from Steam
  finished, with its new sound files in place.
- **The updated Boneraiser Minions (37.10.6) plays** with the runner already released (porthub-3): menus, a run, dying, gold kept after a restart, 60 fps
  with the pad. Android has a sound track playing for it; nobody has listened yet.
- **Fixed in our runner fork, released as porthub-4:** the update asks for two functions the runner lacked (the weekday, for its daily challenges, and
  the screen's refresh rate), and for text shaders that didn't compile. The released build plays without those errors; what's left in its log is Steam's.
- **Set up updates our own builds:** it never updated a port that was already installed, so a fix in one of our forks only reached new installs. It now
  compares our build numbers (the release PortHub installed, else the app's version name) and offers the newer one. Forks installed before this whose
  version name has no build number (Rotating Art, Pocket Wormhole, Rekindled, Alabaster Dawn) can't be told apart and stay as they are, until the port is installed again. Other authors' ports are
  left alone.
- **One runner, several games:** with Butterscotch installed for one game, the other was shown as installed and Play ended in the runner's error. A game
  that runs inside a shared runner now counts as installed only when its own files are there.
- VA-11 HALL-A: one-tap Set up, title screen and menu by touch, on porthub-4. Its optional CRT filter still doesn't compile.
- **Not checked:** the daily challenges themselves, sound by ear, and VA-11 HALL-A past its menu.

### FNA and MonoGame: which games a runner can play (2026-12-23)

- **Four kinds.** Games made with FNA, or with MonoGame for OpenGL, can run on a .NET runner on Android. Microsoft's XNA and MonoGame for DirectX only
  work on Windows. A game's own programs say which they use, and PortHub now reads that (`DotNetFile`), including newer .NET games that start from a
  small program next to a library. A game packed into one program file (Cobalt Core) doesn't show it, so nothing is refused for that.
- **Checked before anything is set up,** for downloads and for the player's own files (`dotNetRunner` in a recipe: both Celeste ports, Axiom Verge and
  Cobalt Core). Celeste's normal Windows version is an XNA game, for instance; only its beta branches aren't.
- **`tools/dotnet_check.py`** does the same on a PC and lists the native libraries a game calls, which have to exist for Android too.
- **The owned games on the PC:** Axiom Verge is FNA; Solar 2 and Stardew Valley (with SMAPI) are MonoGame for OpenGL; Barotrauma, Romestead and Salt and
  Sanctuary are MonoGame for DirectX; Terraria and Underrail are XNA. The app's reader and the PC tool agree. Another system's version of a game can
  be made with another framework.
- **Fixed in our Rotating Art fork, released as build 16 (2026-12-23):** the launcher unpacks a game the first time and kept starting that copy, also after PortHub had set
  up an update. It now compares the contents and adds the game afresh; saves are kept elsewhere. Celeste is left alone, because its copy holds the
  player's mods. Tried on the Retroid in a separate test copy of the launcher: an unchanged game starts as before, and one with a changed file is
  added again and the old copy removed. A copy that's already out of date when the launcher is updated stays so until the game's next update.
- **Saves and input:** both FNA recipes already use the shared places: saves in `PortHub/<game>/Saves`, with Steam Cloud for each, and the launcher's
  own touch controls and gamepad.
- **Seen on the Retroid:** a made-up Axiom Verge with an XNA program was refused in a few seconds with that reason.
  The real one from Steam passed the check, and one-tap Set up went through to the launcher's legal notice.
- **Played on the Retroid with the pad, with the released launcher:** Axiom Verge from a new game into the first room, its save still listed after a
  restart; Cobalt Core 1.2.9 through its opening into the first fight, with the game's sound engine loaded. Both at 60 fps, with no errors of the games' in
  the log. Nobody has listened to the sound, and there were no longer runs.
- **Build 16 on the Retroid:** installed over build 15, Axiom Verge starts and its save is still there.
- **More games tried on both runners:** Undertale and Downwell play on the GameMaker runner, Void War's and MINDWAVE's demos don't. Salt and Sanctuary's
  Linux version is an FNA game and plays, and Solar 2 (MonoGame) runs in a corner of the screen; both need the launcher's build 17, released the same day.
  Results, issues and the plan: `docs/runner-report.md`.
- **Screen size and newer GameMaker games (later on 2026-12-23, released as launcher build 18 and porthub-5):** Solar 2 fills the screen, and Void War's and MINDWAVE's demos play
  into their tutorials. `tools/gamemaker_check.py --runner` now also lists functions that do nothing. The Mali phone also runs 32-bit apps, so the check on
  a 64-bit-only device is still open. Details: `docs/runner-report.md`.

### Linux ARM and native templates: what's worth building (2026-12-23)

- **Linux ARM: no runner of our own.** A Linux ARM64 program doesn't run on Android as it is: it needs Linux's C library, a screen server and graphics drivers around it.
  [Pocket Foundry](https://github.com/JulioFerrero/pocket-foundry) (GPL-3.0, also on F-Droid) does exactly that for Factorio's official ARM64 build and lists
  233 phones that play. PortHub already lists it. Steam's app data on the PC (2026-12-12) has 2277 games and demos: 582 have a Linux version, none of them
  marked as ARM, so there's nothing else to run with it yet. If more ARM builds appear, its runtime is the one to start from.
- **Android builds on Steam:** a few games have an Android entry there. Factorio's and Blasphemous's have no public files, and Blasphemous's says it's for the Steam Frame headset.
- **Native template: Godot.** A Godot game is a pack that Godot's own player opens. That player is open source (MIT) and published for Android
  for most versions, as `org.godotengine:godot` on Maven Central (44 to 98 MB). It has to match the version the game was made with.
- **`tools/godot_check.py`** reads that version, whether the pack or its scripts are encrypted (then it's left alone), and which add-ons need native code.
- **The owned games on the PC:** 18 Godot games. Two are encrypted. Eight have native add-ons, mostly GodotSteam. The other eight are Ball Fall, Brotato, Buckshot
  Roulette, Luck be a Landlord, Lumencraft, Road to Vostok, Unnamed Space Idle and Vital Shell; most of these come with a Steam library too, so their scripts may expect Steam functions the plain player lacks.
- **First try: Buckshot Roulette** (Godot 4.1.1). The port PortHub lists has the whole game inside, so it needs replacing anyway. Ball Fall has an official Android version and is left out.
  Twelve of its scripts call Steam (73 names), so it needs a stand-in that says Steam is offline. See below for how it went.
- **HTML5 and RPG Maker:** CrossCode (NW.js), Rakuen (RPG Maker XP) and two Electron games are owned. mkxp-z (GPL-2.0) is the project to look at for RPG Maker XP to VX Ace.

### Godot trial: Buckshot Roulette (2026-12-23)

- **It plays.** The user's own PC file, unchanged, on Godot 4.1.1's Android library in a test app (`tools/godot-runner`). On the Retroid with the pad: menu, both rooms, signing the
  form, picking up the shotgun, a shot, and the Dealer taking his turn. On the Mali phone (Mali-G68): by touch up to the Dealer's table.
- **Speed on the Retroid:** 57 fps in the first room, 34 to 47 at the table. Shadows were the cost: 17 lamps cast them, 6659 draws a frame. Only the nearest four do now; the first room
  went from 26 to 58 fps and looks the same. **On the Mali phone** four give 15 to 21 fps; with one, the first room runs at 53. The table wasn't measured with one.
- **Fixed for any game in the runner:** PC textures, things hidden with `transparency` showing up, taps that only pointed. Steam is a stand-in that says it isn't there,
  so there's no multiplayer, leaderboard or achievements.
- **Godot's desktop renderer** also works on the Retroid, at half the speed (31 against 58 fps).
- **Not checked:** a whole match, saving, sound by ear, long runs, and any other game. The first room takes about 30 seconds to load, the first menu wasn't timed.
- **Left before PortHub can offer it:** building it on the device from the player's files, the SD card, saves in `PortHub/<game>/Saves`, a fuller Steam stand-in, and shadows per device.

### Buckshot Roulette in PortHub (2026-12-23)

- **Set up builds it.** PortHub downloads the player's own game (about 450 MB; only the program, not the soundtrack), fetches Godot's engine from Maven Central (17 MB, checked), and
  builds the game's app on the device (`GodotBuilder`, `tools/godot-runner/template`, 235 KB in PortHub). Run on the Retroid from start to finish. The recipe that had the whole
  game inside is gone, and so is its OpenPortsGames entry (`Catalog.UNLISTED`).
- **SD card:** the game's file stays there if the download was there. Saves are in Internal storage `PortHub/Buckshot Roulette/Saves`; a changed option was still there after a restart.
- **Played by touch alone:** door, walkway, form, name, two turns. Back opens or leaves menus like Escape. 58 fps in the first room, 55 at the table.
- **Shadows** start at four lights and drop by one while the graphics chip is too slow. On the Retroid it ends at one, sooner than the first room would need. Not yet run on the Mali phone.
- **Settings:** a frame rate limit; 30 FPS measured at 30.0. Safe mode is offered; it hasn't been tried.
- **Build again** now works for games whose files were moved out of the download, Hades II too, without downloading them again. "Rebuild game" in the settings still downloads.
- **A game update to another Godot version** is refused with a message that says so, and so is an encrypted pack.
- **Shared with the macOS runner now:** making the app from its template, the storage question, the setup steps. Hades II itself wasn't built again after that.
- **Not checked:** a whole match, a match's own save, sound by ear, long runs, other devices. The game has no Steam Cloud saves. PortHub can't back up its saves from the settings page yet.

### Config files in a game's settings (2026-12-23)

- **Config files** on the Graphics tab: PortHub finds the .ini, .cfg and .conf files in a port's game and saves folders and lists what they hold, by section or by search. Only the
  value changes; comments, order and encoding stay. The original file is kept in PortHub's own storage and can be put back. Recipes name other files (`config.files`; Cobalt Core, Hades II).
- **Choices on the tab itself**, like a resolution, come from `config.options` in the recipe, and only once seen working on a device. None yet.
- **Vice City (reVC)** showed why: at any resolution but the screen's own, it quits while starting. So it has no Resolution row, only its file.
- **Checked on the Retroid** with Vice City: search, an edit, saving, the original put back. **Not checked:** other games' files. Oblivion's port writes its resolution itself at each start,
  Deus Ex has a settings screen of its own, and binary settings (Slime Rancher, Bomb Rush Cyberfunk) can't be shown.
- **PortHub can't reach** files a port keeps in its own private folder.

### Two more Godot games (2026-12-23)

- **Godot 4.4.1** has a template too. A game made with another patch release of the same version (4.4.x) runs on it.
- **Vital Shell** (made with 4.4.2) and **Overlooting** (4.4.0) are 1-Click and play on the Retroid at 60 fps. Vital Shell: pad, two waves of the first level. Overlooting: touch, three fights, loot,
  equipping by dragging, Continue after a restart, Quit. Steam Cloud saves are found; bringing them in hasn't been tried, and uploading is off. Sound hasn't been listened to.
- What the two games needed, now in the player for every Godot game:
  - The Steam stand-in is made before the game's own autoloads (`boot.gd`). Vital Shell crashed without it.
  - The `logs` folder that Godot only makes on a PC. Godot Mod Loader crashes without it.
  - The first finger is a mouse, not a touch. In Overlooting the first tap on an enemy only closed the popup that pointing had opened.
  - Hiding Android's bars, and the resolution setting, which Godot 4.4 needs done differently.
- **Resolution:** 720p checked in Vital Shell and Buckshot Roulette (from the size of the picture Android gets). 900p uses the same code and wasn't tried.
- **Storage question:** when a game was closed while Android asked for file access, its next start stayed black. `StorageActivity` now starts over; the Unity games share it. Checked on the Retroid: the question shows again. If Android kept it from the closed game, the game opens on the next Play.
- Buckshot Roulette was checked again with these changes: menu to table by touch.

### HoloCure (looked into, 2026-12-23)

- The Steam version (0.7) is a GameMaker game compiled to Windows machine code (YYC). Its data.win has no code in it, so Butterscotch can't run it. There's no Mac or Linux version to start from.
- **Box64 or FEX:** possible in principle. `tools/hades-runner` already runs a Windows game's x64 code through Box64 without Wine. HoloCure uses 343 Windows functions from 21 DLLs, and draws with Direct3D 11, which Hades
  doesn't: that needs DXVK on top (1.10.3 is the last for Vulkan 1.1, which the Retroid's own driver has). FEX fits best with an ARM64EC Wine, which PortHub doesn't have. Speed is unknown. Not started: the user decides.
- Otherwise left: the Windows program in full Wine (shelved: native only), rebuilding 33,000 compiled functions by hand (not realistic), or the developer making an Android build.
- One comment on a mod page says builds up to 0.5 weren't compiled this way. Those were on itch.io before the Steam release; not confirmed, and not something PortHub can download.

### Shared touch controls and mods (2026-12-23)

- **Unity games have PortHub's touch controls** (the ones Hades II's runner had): layouts, editor, quick menu, and the settings in the Controls tab. A game set up before this needs
  Set up again. Stacklands keeps its own touch buttons.
- **How they reach the game:** `VirtualPad.java` sends the events an Xbox controller would. With no controller connected it adds one to the game process's own copy of Android's device list,
  where Unity looks controllers up. Android 9 and later block that list from reflection; `tools/bridge/pad` opens the two classes, in that process only. No game was patched for it.
- **Checked on the Mali phone (Android 13), which has no controller:** Bomb Rush Cyberfunk: stick, A and B in the menus. Enter the Gungeon: intro, character choice, walking, the tutorial's
  first room, pause menu, Exit. The game gets no input while the quick menu is open. A simulated controller connected during play hid the controls; they came back after it was gone.
- Taps beside the controls landed 94 pixels off on a phone with a cutout; fixed in the shared overlay. Bomb Rush Cyberfunk's menus only follow a tap and need A to press, also with the controls off.
- Unity games keep the screen on now, as Hades II does. It went off during a cutscene.
- **Not checked:** R2 and L2 having an effect, two fingers at once, TUNIC, Megabonk, Risk of Rain 2, Darkwood, Slime Rancher, 32-bit players, and Android versions other than 13.
- **Other runners:** Godot can use `VirtualPad` next to its "first finger is the mouse" rule. Hades I's runner reads events in C and needs a small native function, as Hades II's has.
  Butterscotch and Rotating Art Launcher have touch controls of their own. Ports by others can't be given any from outside.
- **Mods:** a mod that lacks another one, or is there twice, says so. "Add a mod (ZIP)" is there for every game with a mods folder, not only Fields of Mistria, and a newer copy keeps the old
  one's options. "Turn all mods off" remembers which were on, and safe mode uses it. Checked on the Retroid with Slay the Spire 2 and a test mod, except safe mode.
- **Not done:** mod loaders for Unity games (CrewBoom for Bomb Rush Cyberfunk) and Hades I mods, which is on hold.

### MONOMOON and Godot 4.6 (2026-12-24)

- Made with Godot 4.6.0 (GL Compatibility), not encrypted. PortHub runs it with 4.6.3, as `monomoon-godot`: 1-Click. Verified since the maintainer played and saved on the Thor; its log shows the save written and loaded again.
- **It closes without Steam.** The user decided that PortHub may answer with the real state of the player's own account: see "Games that need Steam" in `tools/godot-runner/README.md`.
- **Tested on the Retroid Pocket 5:** Set up, "Steam confirmed the game", menu, intro and the first area at 60 fps, 2.2 GB of memory, sound playing, both sticks and triggers, touch in menus, pausing. Started from the
  home screen it uses the saved answer; without one it says to press Play in PortHub. Buckshot Roulette (4.1.1) rebuilt with the same changes: menu at 60 fps, no errors.
- **Steam Cloud saves go both ways since 2026-12-24.** Steam's own rule for the game is `SavedGames/save*.cfg`, so settings, logs and the game's `.bak` copies aren't sent. The account's cloud was empty, and until then PortHub only
  replaced files Steam already had: a recipe can now name the files that may be new there (`"new"` in its saves, taken from Steam's data about the game).
- **Not tested:** a real upload of a new file to Steam (unit tests only; the first is the maintainer's), a "no" from Steam, signed out, the 30 days running out on a device (unit tests only), longer play.
- **There's another port,** [monomoon-android-unofficial](https://github.com/clankerlicious/monomoon-android-unofficial) (GPL-3.0, source, 4 stars, 0.8.1, tested with 1.0.33). It replaces the game's Steam script with one that's
  always off, so it doesn't check who has the game. Not listed. Its notes showed the wrong trigger values, now fixed for every Godot game. It also has touch controls and a second-screen trackpad.
- Godot 4.6 marks the window as full screen with `--fullscreen` but never hides Android's bars, so the game was drawn at 2x instead of 3x. `GameActivity` hides them.
- **Open:** touch controls for playing (`VirtualPad`), Vital Shell and Overlooting not rebuilt with the last changes. The same Steam answer could settle Solar 2, which runs as the demo.

### Players' reports and Discover's groups (FGE-031, 2026-12-24)

- **"Say how it runs"** is in the game's menu and under Compatibility, for installed games: four answers from "Plays well" to "Doesn't start", how smooth, and what goes wrong. It makes a short text with the port and
  its version, the device's model, chips, Android version and graphics driver, the game's settings (can be left out) and a note. No name, account or device id. The player reads it first, as with other reports.
- **Nothing is sent.** It can be shared, copied or saved, and it has no GitHub button: the plan keeps good news out of the bug reports. The player's own last answer shows on the game's page.
- **"What players say"** under Compatibility reads `assets/community.json`: how many players said what, on this model first, then on the same graphics chip, then on others. Reports about the installed version count alone;
  if there are none, older ones show and it says so. It's kept apart from what PortHub tested, and changes nothing about what's allowed.
- **Accepting reports:** `tools/community_reports.py` makes that file from a folder of reports somebody has read. It refuses anything that isn't one report of a known port, counts a report once, and counts only a
  sender's newest for a port and model. Senders, notes and ids don't get into the file. Taking a report's file away takes it out again.
- **Discover** has "Not tested yet" and "Can't be set up" (with the reason on the game's page) next to "Tested by PortHub", and its search also finds a game's other names.
- **Checked on the Retroid:** the questions, the report, the answer on the game's page, the two groups, search by another name ("nuclear" finds Fallout). After closing the keyboard in Discover's search with Back, L1 did nothing in a test over adb; not looked into. `community.json` is empty, so the lines about other players were only checked in tests.
- **Open:** how reports reach us. That's the report gateway, which needs the user's OK for hosting. Then also: reporting a bad report, and new lists without a new PortHub version. The plan's "research" group (games looked
  into, without a port) isn't in the app; those notes are in `docs/`.

### Report gateway (planned, 2026-12-24)

- The plan is in [report-gateway.md](report-gateway.md): a free Cloudflare Worker and database, a GitHub App for one private repository.
- **Step 1 done:** the service is in `tools/gateway`, with 30 tests against a local database and a pretend GitHub: duplicates, twenty copies at once, floods, lost answers, GitHub's limits, a withdrawn key, two runs at once,
  a maintainer's edits, deletion, and made-up private details, which reach neither the database, the log nor an issue. The service and `ReportCleaner` are tested with the same examples.
- `tools/community_reports.py --fetch` brings waiting "how it runs" reports to the maintainer's computer; tried with a local database.
- **Not tested:** anything online. The trial has to show whether signing in to GitHub stays under Cloudflare's 10 ms of processor time, and that no key is in the APK.
- **Step 2 done (2026-12-24):** PortHub can send, but **normal builds can't**: the address comes from the Gradle property `porthub.reportsUrl`, and without it there's no Send button and nothing that could send.
  - "Send it to PortHub" opens a page that says who gets the report, what they see and how long it stays, asks what a problem is about, and shows every field that is sent. The button there is the consent, for that report only.
  - Logs and settings aren't sent. A setup error goes along only with a report about setting up, a crash's first lines only with one about a crash.
  - A sent report says so only after the server's answer. Without one PortHub tries again while it's open, for seven days. "See what is sent" and "Delete it from the server" stay under About & diagnostics for as long as the server has it.
  - **Checked** with PortHub's own sender against the real service on a PC: every kind, the same report twice, the largest size, an outdated consent text, deleting. On the Retroid: a report about MONOMOON sent and deleted again;
    one while the service was switched off, then taken back; one without a connection, which arrived by itself 47 seconds after it was back. The normal APK has no address in it.
  - The service grouped crashes in a game's own library wrongly after PortHub's cleaning (it read the path only up to its first space); fixed, with a test.
- **Next:** step 3, the trial online. What the maintainer sets up first is in [tools/gateway/README.md](../tools/gateway/README.md#setting-up-the-trial).

### Supporter Preview (2026-12-24)

- **Lean, as the V7 plan asks:** a Ko-fi page with posts for supporters, no server, no lock. The plan, the steps for a preview, a post's text and the open decisions are in [supporter-preview.md](supporter-preview.md).
- **In PortHub, switched off** until there's a Ko-fi address (`-Pporthub.supportUrl`): Settings > Support PortHub, with the page's button and the two release channels.
- **Previews can be made:** a version like `0.5.0-preview.1` marks PortHub as PREVIEW and moves to the finished `0.5.0` by itself. Before, the updater ignored the suffix, so a preview would never have been offered it.
- `tools/check_release.py` knows previews: version codes above every earlier preview's, and the source public under its tag.
- **Not done:** the server for checking supporters, and choosing the channel in PortHub. **Not tested:** a real preview with its tag, and updating from one to a published release.

### Report gateway, step 3: the trial works online, switched off again (2026-12-24)

- The database, the service and the timer run on Cloudflare; `GET /v1/status` answers `open: false`. The GitHub App has one private repository.
- **Passed:** a report sent from PortHub on the Retroid became an issue in the private repository at the next timer run; so did a second problem. "Delete it from the server" emptied the report and removed its sender mark. Wrong values were refused, and the 11th message in an hour got "later".
- **Processor time:** the two timer runs that signed in to GitHub used 18 and 25 ms, taking a report 2 to 13 ms. The free plan gives 10 ms. Cloudflare allows going over now and then and ends a service that does it all the time. Both runs finished.
  A run signs in only when there's an issue to write. **Before real use:** make a run that was ended show up (it leaves its lease behind and records no failure), and decide whether the paid plan, $5 a month, is needed.
- **Not tested online:** the Thor, a flood, a withdrawn key, GitHub being down, old reports deleted after 30 days. The tests on the computer cover the last three and floods.
- **Before real use:** another address. The `workers.dev` name belongs to the owner's whole account and would be readable in every PortHub. The trial's address goes only into test builds.

### Report gateway: the real server, switched off (2026-12-24)

- It's at `https://reports.needsome.space`, the owner's own domain, with its own database and no other address. The rest of the domain wasn't changed.
- **Runs that are cut off are noticed now.** After an hour of them, the next run that gets through opens the usual warning issue, and `/v1/status` says `stuck` in the meantime.
- It uses the trial's GitHub App and private repository for now; the trial stays off, so the two don't mix. The plan gave each its own.
- **Passed:** with its keys set, a report from the Retroid became an issue at the next timer run and could be deleted from PortHub. Switched off again.
- **Not done:** switching it on for players, and a PortHub release with the address (`-Pporthub.reportsUrl=https://reports.needsome.space`).

### Copies from any store (2026-12-24)

- **Judged by the files:** 13 recipes name the game code they were tested with (`tested`). A GOG or Epic copy, or the player's own folder, with the same code counts as tested. Another version gets a note after the download and in About this port.
- **Other layouts:** a game a folder deeper, a Unity data folder with another name and a deeper `data.win` are found. When two folders could be meant, PortHub doesn't guess. Missing files are asked about before a download is set up.
- **GOG's Galaxy library** has no Android version. The Unity patcher makes it fail with its own error, which games expect, instead of crashing them.
- PortHub doesn't turn one store's files into another's: the versions differ in code only the developer has.
- **Steam's answer:** the IL2CPP loader's stand-in said yes to everything. That's gone; the next section has the rule that replaced it.
- **Fixed on the way:** FMOD callbacks from the ninth on went to the wrong place.
- **Tested on the Retroid:** Megabonk built again: a run at 60 fps with the player's save, and 25 of 25 starts without a crash. Enter the Gungeon built again with the rebuilt patcher, as far as its intro.
- **Not tested:** a real GOG or Epic copy (unit tests only), a real game with Galaxy (a small made-up one only), TUNIC, and the Thor. TUNIC and Megabonk apps built earlier keep the old stand-in until they're built again.

### The pre-merge review of pull request 28 (2026-12-24)

- **When Steam is asked:** only for games that can't run without it (MONOMOON), or whose online features we want to keep. Games that run fine without it and are mostly played offline start without asking, so there's no 30-day check:
  TUNIC, Megabonk, Bomb Rush Cyberfunk and Risk of Rain 2. No game is told that the player owns it unless Steam said so. Megabonk gets the player's own SteamID, which names its save folder.
- **Cut-off save changes** in the 64-bit Unity and other shared-runner games: when one save couldn't be written because a file had its folder's name, undoing the others failed too. Only Linux shows this, so the tests on Windows passed and the CI run found it.
- **Zip files:** impossible file counts and sizes are refused, and so is the same path twice, also in other capitals. 6,000 randomly damaged zips are part of the tests.
- **Updates:** within six hours of a check, PortHub shows what it found instead of asking GitHub again.
- **Report service** (not put online yet): the limits hold when reports arrive at the same moment, and deleting a report or its 30 days ending takes its words out of the issue. GitHub keeps an issue's earlier versions, and the consent text says so.
- **Which ports there are:** Discover's front page has a second row with the ports that aren't 1-Click, and a separate page, Add your own game files: four steps, then which system's version and files each port looks for. A port's page says it too. The Library stays the player's own games.
- **TUNIC without the Steam check, played on the Retroid (2026-12-24):** set up from the player's own Steam copy, it reaches the title at 60 fps, starts a new game, walks with the stick, pauses, and loads its save after a restart. The first start after Allow works too. Sound and longer play weren't checked. In tests, use the built-in pad only: adb's `input keyevent` counts as a second controller, and the game then ignores the real one. Force-stopping a game while Android asks for file access leaves the question open, and the next one shows as a black screen until the game is swiped away in the recent apps.
- **Downloads to a slow SD card:** PortHub gave up on TUNIC while Steam's files were still getting their folders, thousands at 0.3 seconds each. That counts as progress now.
- **Lint:** no errors left, and the CI build fails on new ones. Since later that day it runs on every pull request.
- **Tested:** Megabonk on the Retroid without a Steam check, with the player's save and as a new player, whose save goes to the folder Steam uses. Updating from 0.4.2 on an Android 16 emulator, sideways and upright.
- **Not tested:** a device that runs only 64-bit apps, Android 10, a Samsung phone.

### UI review 003 (2026-12-24)

- **Add games** (`ui/AddGames.kt`) is one page for three ways in: a store, PC game files, console files. It opens from the first-run guide, Home, the Library and Discover, and Back returns to where it was opened (`StartScreen` keeps the pages).
- **Files first:** pick a folder or a zip and PortHub says which game it is (`Actions.identify`: file names first, then the same check a setup does). A copy its port can't use is shown with the reason. If PortHub can't tell, the player picks the game from the list. **Game first:** the same list, or the game's own page. Both end in the same setup, which checks the files again.
- **Accounts** has only stores now. Settings got Game sources (the player's own PC and console files) and System files and keys. A Switch conversion asks for the keys where they're needed.
- **Permissions:** the first-run guide no longer asks for any. File access is asked for when a console folder is added or a game needs it, on a blue card. Warnings are amber, failures red.
- **Discover:** Add games and search stay at the top. Without a store the page leads with adding games and ways to browse; with one, or with chosen files, with the player's own games. "Not owned" is gone: without a store nothing is said, with one it's "Not in your libraries". The count of games is split into tested and not tested; games that can't be set up are counted apart. The unfinished collection is gone.
- **Game page:** how the port fits the device is above the button, and meeting the requirements isn't called tested. File names moved into File requirements, and Port and credits names who made the port. The file question has Cancel, and leaving Android's picker returns to it.
- **Pictures:** Steam's box-art stand-in with grey blurs isn't used; a wide picture in a tall space sits on the dark card.
- **Home, Library:** empty ones lead with Add games and Browse ports. The space left in the menu opens Storage.
- **The player's own files make a game theirs:** it's in the Library and on Home, tagged Your files, and counts for no store.
- **Controller:** Discover and the add pages take the first press after a touch, as Home and the Library did.
- **Tested:** an Android 16 emulator without accounts, upright and sideways: first start, a folder, a ZIP, a damaged ZIP and a folder that isn't a game (small made-up files), leaving Android's picker, and Back. The Retroid, signed in, with a controller.
- **Not tested:** cancelling during a long search, a full disk while importing, enlarged text, and a setup from start to finish with a real game's files on this version.

### UI review 004: importing games (2026-12-24)

- **One page for the answer** (`FileCheckScreen`): what was found, each check on its own row, the storage it needs, and how the port fits the device, apart from the files. Missing files are named with what to do about them; a wrong game, an unknown folder, a damaged ZIP and a full disk each have their own words and a way on. The check lives outside the pages (`vault/GameImport.kt`), so turning the device or leaving Android's picker loses nothing.
- **Supported PC games:** artwork, search, filters and a second pane sideways. Search, filter and place in the list are kept when the device turns.
- **Choosing files with a controller:** the D-pad can't reach "Use this folder" in Android's picker (seen on Android 13 and 16). A choice made with a controller opens PortHub's own browser (`ui/FileBrowser.kt`, `vault/Folders.kt`), which needs file access and asks for it with the reason. A touch still opens Android's picker, which needs no permission.
- **Controller focus:** on Android 13 a dialog opened with a button came up without focus and lost the next press; every panel now takes it. B goes back on the first press on all pages that share `rememberPageEntry`.
- **Upright:** first setup, adding games, the file check and the empty Home fill the screen, with the buttons in thumb reach (`Reach`). Pages whose buttons were already low enough stay as they were.
- **Another version is told, never refused:** the check compares the game's code with the versions PortHub tested (`Recipe.tested`, 13 recipes) before anything is copied, and says "A version PortHub tested" or "PortHub hasn't tested this version". The setup button stays the same. Still refused, because the port can't run them: a copy for the wrong system, another Unity version or build type than the player, GameMaker code compiled with YYC, and .NET games made with a framework only Windows has. Tried on the Android 16 emulator with real copies: VA-11 HALL-A matched; an older Boneraiser Minions (37.10.5, built 2026-12-15) didn't. That copy was then set up on the Retroid from its own folder, with controller keys only: check, copy, install and start ran by themselves, the save of the newer version loaded, and a short run played at 60 fps with sound and without a crash. The files it came from were unchanged. It's now a tested version too.
- **Type:** one shared scale (24/20/18/16/14/12 sp) for titles, headings and text.
- **Differs from the review's pictures:** search stays on Y, as everywhere in PortHub, and the setup labels stay 1-Click Setup, Semi-auto and Manual Install. Buttons for choosing a folder or ZIP weren't missing (UI-021); the picture was too small to show them. Scanning a whole games folder isn't built; a folder with a few games in it does list them.
- **Tested** with small made-up files: an Android 16 emulator, upright and sideways, for a good copy, missing files, two games in one folder, an unknown folder, the wrong game, a damaged ZIP, cancelling among 24,000 files, a full disk, turning the device during a check and in the list, and text at 150%. The chosen files' checksums were the same afterwards. On the Retroid, signed in, with controller keys only: a folder and a ZIP, up to the setup.
- **Not tested:** the Thor, Android 10 and a Samsung phone. A full setup from a real game's own files was done once, for Boneraiser Minions on the Retroid.

### Is a copy the original? (2026-12-24)

- **What it does:** after the file check, PortHub reads the player's copy in the background and compares it with what the stores shipped (`builds/Originals.kt`, `vault/OriginalLists.kt`). The page then says "Same files as the original from GOG, version 1.2.3.0", or names the files that differ. The setup button works all the time and ends the comparison. No list, no connection: no note. It isn't a virus scan and doesn't claim to be one.
- **Where the lists come from:** GOG publishes every version it still offers, to anybody (`assets/gog_products.json` has the GOG number of 39 games, found by exact name). Steam and Epic give the current version, only to an owner who is signed in. For older Steam versions PortHub has its own list, `assets/originals/<app id>.txt`: path, size and the first 20 characters of the SHA-1.
- **Before each release, and after a supported game updates:** run `python tools/originals.py <Steam's depotcache folder> <steamapps folders...>` on a PC that has the games. It only adds, so old versions stay known. It covers 33 games now. `--gog` looks the GOG numbers up again; check new ones by hand, since two products had the right name and were the wrong game.
- **What counts:** a file is original if any version had it in that place, so files mixed from two genuine versions also pass. Settings, logs and what installers add are skipped. A file that no store shipped is named only if it holds code. If the lists cover less than half of the copy, nothing is said.
- **Steam's empty answers:** Steam often sends only the hash of an app's details. The details are then fetched from Steam's public address by that hash. Those files end in a zero byte that made PortHub drop them, also for big games in the library; fixed.
- **Tested** on the Retroid, signed in: VA-11 HALL-A from Steam (89 of 89 files on Steam's live list, 87 on GOG's 1.2.3.0) and an older Boneraiser Minions (4 of 5 on Steam's live list, 5 of 5 with PortHub's). On an Android 16 emulator without accounts: the same Boneraiser copy, and one with a byte added to `data.win`, which was named.
- **Not tested:** Epic's list, a copy downloaded from GOG, and a very large game.
- **For the legal review:** the lists hold file names, sizes and shortened checksums, and no game content.

### Using files that don't pass the check (2026-12-24)

- **What it does:** when the check refuses a copy or the comparison finds changed files, the page offers "Use these files anyway" under "Choose different files". It opens a warning first: the files could be harmful, the game may not work and may damage its saves, and the player does it at their own risk. The button only works once "I understand the risks and want to use these files" is ticked; "Go back" stays the main button.
- **What it skips:** another game's name, the wrong system or Unity version, missing files, and files that differ from the store's. **What it can't skip:** a folder with nothing the setup could copy, two copies of the game, two files whose names differ only in upper and lower case, and a device the port can't run on.
- **Remembered** per port (`LocalSource.unchecked`): the choice holds for the port it was made for. The file list in the game's settings says "Used without passing the check", and a problem report says so too.
- **Tested** on an Android 16 emulator, upright and sideways, by touch and with controller keys: a changed Boneraiser Minions copy went on into its setup, up to Android's question about installing apps; a copy with a missing file is offered the way round; another game's files for Barony aren't, since nothing in them fits. On the Retroid, controller only: Boneraiser Minions with a byte added to `data.win` was refused, set up all the same, and played at 60 fps.

### UI review 005, supplement: UI-042 to UI-049 (2026-12-24)

- **Focus:** one 2 dp line and a faint tint behind the thing, instead of a glow and Material's wash over it, so artwork keeps its colours (`ui/Focus.kt`, `HandheldRipple`). Plain buttons, switches, tabs and menu rows that relied on the wash have a ring or tint of their own (`buttonRing`, `focusTint`). **New controls need one of these, or a controller user can't see them.** What's chosen has a fill or a mark, so it can't be taken for the focus.
- **Supported PC games:** "1-Click" and "Tested" can be on together, and the rest is under "Filters", so no label is cut off. The details have "What you'll need" above the buttons, and a line between them and the list.
- **Folder browser:** a button per storage, "Parent folder" as a row, and the button names the folder it takes. B at the top of a storage closes it.
- **File check:** "Ready to set up", storage as numbers and a bar, "Device compatibility" on its own card, and numbered steps when files are missing.
- **Add games:** "Online libraries" and "Local game files". Upright, a small card with PortHub's mark replaces the large picture.
- **Differs from the review's pictures:** upright, the choices sit in the middle and the last actions at the bottom, not all at the top, so they stay in thumb reach.
- **Also fixed:** turning the order of the games around left the list at the old end.
- **Tested** on an Android 16 emulator (upright and sideways) and on the Retroid with controller keys. **Not tested:** the Thor, a Samsung phone, enlarged text on the changed pages.

### UI review 005: UI-031 to UI-041 (2026-12-24)

- **File check** (`Result` in `ui/AddGames.kt`): the files, what to do and the device stand together, and the buttons stay in place while the rest scrolls, so large text can't push them off the screen. When it doesn't all fit, each card is a stop for a controller.
- **An untested version** has a blue note of its own and is set up without a question, also when there's no list to compare it with. Files that differ from every list PortHub has still need the player's word: that's either a changed copy or a version newer than the lists, and PortHub can't tell which.
- **Missing files:** what to do in two steps, and what may happen if the player goes on. Five names on the page, all of them under "View file details"; it was cut at eight before.
- **Unknown folder:** "Which game is this?", the folder's name and the two ways on. The folder is kept when the player picks the game.
- **Folder browser:** Y searches the names in the folder, the buttons are named, long folders load as they're scrolled, and going up returns to the folder left. A card shows only while it's mounted. The question for file access is blue, and "Not now" and Android's picker are beside it.
- **First setup:** "meet the requirements", "may have performance problems", "don't meet the requirements", and that this comes from what the ports ask for.
- **Found while testing, fixed:** turning the device with the browser open put the sheet before it on top; the focus was lost when the comparison put another button in place.
- **Differs from the review:** a copy the port isn't made for can still be used after the warning, as decided on 2026-12-24, where the review has it blocked. A device the port can't run on is always refused.
- **Tested** on an Android 16 emulator: 1080x2400, 1280x960, and 200% text upright and at 1280x720; on the Retroid with controller keys, with a real game from the folder to playing.
- **Not tested:** Android 10, a Samsung phone, the Thor, a 64-bit-only device, a screen reader.

### More games for the runners before 0.5.0 (2026-12-24)

- **New, 1-Click:** Digseum and Nodebuster (Godot 4.2.2, a new template version), Funi Raccoon Game (4.6.3), Undertale and DELTARUNE (GameMaker). Results per device are in `docs/runner-report.md`.
- **Fixed for every Godot game:** a crash in `mobile.gd` when a 3D game deletes things while it plays; the first scene is there before the first frame. Games built earlier get this when they're built again. MONOMOON was built again and reaches its menu; the other older Godot games weren't.
- **Added:** scenes loaded before the game asks for them (`loadFirst`), a stand-in for the Discord add-on, and game icons kept on the device, because Steam doesn't send a game's details a second time and a rebuilt game then lost its icon.
- **Left out:** 12 is Better Than 6 and Road to Vostok, see the report.
- **Not tested:** Undertale on the Retroid, DELTARUNE on the Thor and past Chapter 1's start, progress saves of Funi Raccoon Game, Steam Cloud for the new games, other devices.

### Second round of games before 0.5.0 (2026-12-25)

- **New:** Magic Archery, A Game About Feeding A Black Hole, Arctic Eggs, Ballionaire (C#) and Outhold on the Godot runner; 12 is Better Than 6 (back), Risk of Rain and DEADBOLT on
  the GameMaker player, published as porthub-6. Results are in `docs/runner-report.md`.
- **Official Android versions:** a game's page links to the one on Google Play when there is one (`androidApp`). An owned game is added whether or not it has one.
- **Input for Godot games** is handed over right before a frame, as a precaution against Digseum's empty box. The fault itself was never brought about here.
- **A port listed twice:** the catalog can name the same port a second time. BioShock Remastered from Steam was offered "Android Classic Port", which downloads files that port can't
  use. An automatic listing is now left out when a recipe of ours for this game names the same repository.
- **BioShock Classic not verified:** the port plays GOG's Classic (build 127339) only, and the maintainer has BioShock Remastered on Steam.
- **BioShock Remastered:** asked for as a port of our own. The Classic port (GPL-3.0) can serve as a reference for its Windows layer, but Remastered is another program, so the
  conversion starts over, and a converted game can't be published: it would have to happen on the player's device. To be looked at after 0.5.0.
- **Batman: Arkham City, Arkham Asylum and Arkham Origins** by Plastiquewind, from the player's Steam copy; results in `docs/recipe-migration.md`. PortHub only links to them.
- **Mewgenics** through MewDroid Duo and **Daggerfall** through Daggerfall Unity's Android build, from the player's Steam copies; results in `docs/recipe-migration.md`.
- **CrossCode** on our build of RadicalFishPorts, the app Alabaster Dawn already uses.
- **Terraria** with tModLoader, on our launcher (`porthub-19`). Without tModLoader it doesn't start there: it needs the launcher's Mono engine, which build 19 only picks for Celeste. tModLoader plays without mods too, so the plain game isn't offered. tModLoader is meant for owners only, so PortHub asks Steam before each start and passes on the true answer; it holds 30 days without internet. A GOG copy is recognized by tModLoader's own checksum. Mods are `.tmod` or ZIP files, added and switched in the game's settings. With mods because the official Android version has none (asked for by the maintainer).
- **Games of many small files** (`data.manyFiles`): an SD card makes and removes about 40 files a second, so Terraria's 12,000 took longer than its download. Such a game goes to internal storage when 4 GB are free there, card or not.
- **Store links** (from the reviewer's "Compact storefront links"): one line under a game's name with the shops that sell it: Steam, GOG, Android (Google Play), itch.io, Amazon or an official site. PortHub works out Steam from the app id and Google Play from `androidApp`; GOG and itch.io pages come from `store_links.json`, which `tools/store_links.py` checks one by one and rewrites. Games Steam no longer sells get no Steam link. Epic is left out: its shop refuses automated checks, and the maintainer decided against links we can't check (2026-12-25).
- **Activity** no longer lists a stopped setup while another installer of the same game is running, or after one finished. Play starts the installer that was set up last.
- **Our builds of other ports** are updated by Set up even when PortHub didn't install them: the build number is read from the app's version code (1000 + build).
- **To look at next:** the ports of [XHYN-PH](https://github.com/XHYN-PH) (Resident Evil 7 and 2, The Forest, Watch_Dogs, Outlast and others), asked for by the maintainer. Each is checked first: source, license, what it needs, whether the maintainer owns the game.
- **Compatibility:** the games played since 2026-12-24 say so on the device they were played on, and a recipe can name the graphics chips its author made it for (`gpu` in `compatibility.json`).
- **Not tested:** the second round's games on the Thor, except 12 is Better Than 6, which the maintainer is trying; Steam Cloud for them.

### Reports switched on, PortHub 0.5.1 (2026-12-25)

- 0.5.0 went out without the report server's address, so it could only share reports. 0.5.1 has it, and `tools/check_release.py` now refuses an APK without it.
- The real server got the fixes from the pre-merge review first (it still ran the code from before them), then was switched on. No database changes were needed.
