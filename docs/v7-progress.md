# V7 progress record

Tracks work on the PortHub Consolidated Development Handoff V7. Each phase ends with a checkpoint here: what changed,
what was tested and how, what is blocked, and which phase comes next. "Implemented" and "verified on a device" are
recorded separately.

| Phase | State |
|---|---|
| 0 Baseline and safety contract | Done 2026-12-15 |
| 1 GOG authentication | Done 2026-12-15; GOG sign-in confirmed on the Retroid |
| 2 Source and build contract | Done 2026-12-15; Darkwood's setup confirmed on the Retroid |
| 3 Device compatibility | Built 2026-12-15; committed before the maintainer's test |
| 4 Setup orchestration and bridge | Built 2026-12-16; committed before the real-game test, so the gate is still open |
| 5 Pilots and Silksong | In progress: GOG Linux downloads built 2026-12-16, Enter the Gungeon's GOG copy plays; Silksong on hold |
| 6 Manual Steam Cloud | Committed 2026-12-16; uploads on for Enter the Gungeon only |
| 7 Settings, drivers, mods and touch | Built 2026-12-16; drivers and touch still need the maintainer's test |
| 8 Recipe migration | In progress: 25 recipes changed, 8 set up on the Retroid (7 run, saves checked in 6), 75 not started |
| 9 Supporter Preview | PortHub's side built 2026-12-24, switched off ([supporter-preview.md](supporter-preview.md)). Waits for a Ko-fi page and the legal review |

## Phase 0: baseline (2026-12-15)

- **Base commit:** `01839b7` (`origin/main`, PortHub 0.3.13, versionCode 43). **Branch:** `claude/v7`.
- **App code changed:** none.

### Build and signing

- Android Gradle Plugin 8.13.0, Kotlin 2.2.21, Gradle 8.13, Java 17 target, minSdk 26, targetSdk and compileSdk 36.
- The `release` build type signs with the debug key of the computer that builds it. Updates install only over an app
  signed with the same key, so losing that key would strand every installed copy. Phase 9 plans a release key and its
  migration; until then, releases must come from the same computer.
- The baseline build and the 0.3.13 release build have the same signer, so it can update installed copies.
- Release builds need `-Pporthub.hadesAssets=<folder>` with the generated Hades I runner and recipe. Without it the build
  succeeds but leaves Hades I out; that was the only difference in file names between the two builds. The folder isn't in the
  repository (0.3.13 used `B:/Work/darkwood-port/hadesassets`).

### Recipe schema

- `recipes.json` has 134 recipes: 17 verified, 17 unavailable, 15 with a save location. `extra_ports.json` lists 440 more ports.
- V7's appendices cover every live ID except `darkwood-unity`, which was added in 0.3.13. Hades comes from the
  optional runner assets, and Silksong is only proposed.

### Where V7's findings stand in this code

- **Downloads** (`Actions.kt`, `doDownload`): Steam passes the system, branch, depots and file filters. GOG and Epic take only the
  game and a folder.
- **Download state** (`GameFiles` in `Store.kt`): keyed by store and game ID, with a done flag and a branch. The account, platform
  and manifest aren't recorded.
- **Matching** (`RecipeRepository.forGame`): Steam by app ID, GOG and Epic by title.
- **Automatic cloud import:** only Hades does it, on first install (`Actions.kt`). Phase 6 removes it. Every other game downloads
  saves only from the cloud menu, and nothing is uploaded.
- **GOG sign-in** (`AccountsScreen.kt`, `StoreLoginScreen`): `removeAllCookies(null)` doesn't wait for the cookies to be cleared, so
  the page can load first. Page errors, timeouts and WebView crashes aren't handled, and only Epic has a browser fallback.
  This is a likely cause of the blank page, not a confirmed one.

### Safety contract

- Saves, settings and downloads must survive every phase. Old `done_` and `branch_` records are re-checked when migrated, not trusted.
- No sync on launch, exit, resume, timer or update.
- No game files, Unity, FMOD or Wwise files, or compiled game output in the repository or releases.
- Nothing is pushed or released without the maintainer's approval and a device test.

### Added to V7 by the maintainer

- The UI should look like the plan's pictures (V7 pages 31 to 36; asked 2026-12-16). Build with `ui/Panel.kt`, take screenshots and
  compare before calling a screen done. Still to come in Phase 7: the settings cog beside SYNC; Game settings with the tabs
  Graphics, Controls, Mods, Saves and Advanced (purple underline, label over a full-width dropdown row, mod cards, Reset
  profile / Done); the touch layout editor, its presets and the in-game quick controls.

- Phase 7: grid images must fit their cards. Cover view crops 2:3 box art to a square, and the wide cards crop art that
  isn't Steam-header shaped. Covers `LibraryScreen.kt` and `Explore.kt`.
- Phase 6: downloaded cloud saves must reach the folder the game reads, with no rebuild. Seen with Megabonk.
- With Phase 1, at the maintainer's request: the Android 10 startup crash (issue 5).

### Test devices

| Device | Android | WebView | PortHub | Free space |
|---|---|---|---|---|
| Retroid Pocket 5 | 13 | 109.0.5414.123 | 0.3.13 | 26 GB |
| AYN Thor | 13 | 109.0.5414.123 | 0.3.12 | 10 GB |

Both have the same old WebView, so neither covers a current one.

### Baseline checks (run 2026-12-15)

| Check | Result |
|---|---|
| `gradlew testDebugUnitTest` | 100 tests, all pass |
| `gradlew assembleRelease -Pporthub.deviceOnly=true` | Builds |
| `gradlew lintDebug` | **Fails:** 7 errors, 97 warnings in the app |
| `tools/check_recipes.py`, signed in to GitHub | 108 pass, 9 false failures; after the fix below, 108 pass and 26 are skipped |

- **Lint, Android 10 and older:** `isExternalStorageManager()` needs Android 11. It's called in `AccountsScreen.kt`, `Backups.kt` and
  `DataPlacer.kt`, and is the cause of issue 5. A fix exists, tested on Android 10 and 16 emulators, but isn't committed here.
- **Lint, Android 8:** four errors in `ApkInstaller.kt` line 220, where signature checks use Android 9 calls. Not fixed.
- The recipe check needs `GITHUB_TOKEN`; without it, GitHub's hourly limit fails about half the recipes.

### Changed

- `tools/check_recipes.py`: games PortHub builds on the device have no release to look up, so they're skipped instead of failing.
- `docs/v7-progress.md`: this record.

### Not tested

- The baseline APK was built but not installed or run on a device.
- No store sign-in, download or Set up was run for this phase.

### Blockers

- C: on the build computer is nearly full (254 MB free at the start, 9.5 GB after closing idle emulators and Gradle).
- Silksong needs a Steam or GOG copy.

### Rollback

Nothing to migrate. Reverting the two files above undoes this phase.

### Next

Phase 1, GOG authentication. It needs the maintainer to sign in to GOG on a device, and a device or emulator with a
current WebView to compare with version 109.

## Phase 1: GOG authentication (2026-12-15)

Branch `claude/v7`, on top of `01839b7`.

### What caused the blank page

- **Reproduced:** GOG keeps its form hidden until Cloudflare's security check (`challenges.cloudflare.com`) has loaded. With that
  server unreachable, 0.3.13 showed an empty page and nothing else. An ad-blocking DNS, VPN or filtered network can do this.
- **Reproduced:** with WebView 74 (Android 10 emulator), GOG's security check can't run, so the page can't finish signing in. Epic's page stays
  empty and was drawn over the browser steps.
- **Reproduced:** offline, 0.3.13 showed the WebView's raw error page with no way to retry.
- **Not reproduced:** the old-cookie blank page noted in the code, and a form collapsed to 0 px. The fixes for both are kept.
- It isn't known which of these any particular user ran into.

### Changed

- `ui/StoreLoginScreen.kt` (new, moved out of `AccountsScreen.kt`): progress bar, 30 s timeout, messages for network, server, certificate and
  page-process failures, Try again, Start fresh, and browser steps for GOG. It names a missing security check and doesn't try to get around it.
- Cookies are no longer cleared on every GOG sign-in. Start fresh clears them and waits for that before loading. A form that stays blank gets one
  fresh start by itself.
- `store/LoginPages.kt` (new): exact HTTPS host and path checks for GOG's final address. Logs hold page hosts only.
- `GogClient.kt`, `EpicClient.kt`: signing in no longer waits for the library. A library that can't be read shows on the Accounts screen with
  Try again, and a GOG game whose details can't be read keeps its earlier entry. GOG's raw token answer is no longer put in error messages.
- `ports/FileAccess.kt` (new) and its callers, and the manifest: the Android 10 startup crash fix.
- `MainActivity.kt`: debug builds open a sign-in page with `--es porthub_login GOG`.

### Tested

| Check | Result |
|---|---|
| Unit tests | 107 pass, 7 of them new |
| Lint | The 3 Android 10 errors are gone. 4 older Android 8 errors remain in `ApkInstaller.kt` |
| Release build with the Hades I runner | Builds; installed over 0.3.13 on the Retroid, which kept its accounts and read 108 GOG games |
| Android 16 emulator, WebView 133 | GOG and Epic pages open. Offline, blocked check (slow and refused) and a killed page process each show the right message. Try again works after offline |
| Android 16 emulator, 1280x640 | The GOG form opens |
| Android 10 emulator, WebView 74 | First launch works. GOG and Epic explain the old WebView and show the browser steps |
| Retroid, WebView 109 | The maintainer signed out of GOG and back in with the new build: works |

### Not tested

- Finishing an Epic sign-in with the new code. For GOG: each of 2FA, Google/Steam/Discord/Xbox sign-in and an expired code; the maintainer's
  test didn't say which way they signed in.
- The GOG browser steps with a real address. Whether GOG's final page leaves the address in the browser is from other tools' use of it.
- Certificate errors, HTTP 5xx answers, Steam sign-in, sign-out, and the AYN Thor.
- OAuth `state` and PKCE aren't used: whether GOG supports them for this client isn't known.

### Rollback

No stored data changed format. Going back to 0.3.13 needs no migration.

### Next

Phase 2, source and build contract.

## Phase 2: source and build contract (2026-12-15)

Branch `claude/v7`, on top of `42533c5`.

### What changed

- **Models** (`builds/BuildModels.kt`): `StoreProductRef`, `BuildRequest`, `StoreBuild`, `BuildRecord` and `BuildVariant`, without Android types.
  `Recipe` gained two optional fields, `canonicalGameId` and `builds`. No bundled recipe uses them yet, and all load unchanged.
- **Download records** (`BuildRecords`, `GameFiles` in `Store.kt`): one JSON file per game in PortHub's private storage with the request,
  store build ID, manifests, every file's size and hash, a hash of the account ID, and a fingerprint. A download is reused
  only for the same product, platform, branch, depots, files and account.
- **Old downloads:** a Steam download with only the old done flag is checked once against the SHA-1 list Steam left beside it. If every file
  matches it gets a record; otherwise Steam checks it chunk by chunk. Old GOG and Epic downloads are checked when Set up or
  the download step next runs. Nothing is deleted or downloaded twice because of the change.
- **Stores:** GOG and Epic report the build they fetched. Unsafe paths are refused, and so are two different files under one
  name. An Epic file list that fails its checksum is refused; before, it was only logged. Files an earlier build left in PortHub's
  download folder are deleted.
- **Wrong builds** (`BuildInspector`, `BuildCheck`): after downloading and before using the files, PortHub reads program headers (Windows, Linux,
  macOS), Unity's exact version and Mono or IL2CPP. A mismatch stops setup, names the difference and keeps the files. GOG and Epic copies of
  games whose port needs a Linux or Mac build are marked as not supported before any download.
- **Copies in shared storage:** PortHub remembers which build it copied. When the build changes, files whose store hash changed are
  replaced even if size and date look right; files that didn't change keep any edits the port made.
- **Interrupted moves** (Hades II): files already moved count as present, so setup carries on where it stopped.

### Tested

| Check | Result |
|---|---|
| Unit tests | 127 pass, 20 new: product ID collisions, changed file of the same size, missing DLC file, wrong platform, wrong Unity version, unsafe paths, ambiguous root, unreadable record, account change, variants |
| Steam record reader, on the maintainer's Darkwood files (PC) | 525 files, 4.8 GB, all match Steam's SHA-1 list; Linux, Unity 2021.3.30f1, Mono |
| Unity versions, 7 of 8 Unity recipes (copies on the PC) | Same as the recipe's. Stacklands not compared: no copy there |
| Public GOG file lists of 24 supported titles | No unsafe paths. One clash, in Serious Sam: The Second Encounter's `goggame` notes, which is now allowed |
| Recipe check | 108 ok, 0 failed, 26 skipped |
| Lint | The 4 old Android 8 errors in `ApkInstaller.kt` remain; none new |
| Retroid | Installs over the Phase 1 build and starts; accounts kept. The maintainer ran Set up on Darkwood again: the old 4.5 GB download was kept, the app was rebuilt, the game's stored data wasn't copied again, and it works |

### Found on the way

- Singularity's required "files" are folders, so PortHub always reported them missing. Folders now count.
- A recipe whose required files are all missing now stops instead of copying anyway. If only some are missing it still warns and goes on.
- On GOG, Gravity Circuit doesn't have the `win64_steam` folder its recipe needs, and the search for Celeste, Fallout and Hollow Knight found other products.
  Phase 5 or 8 needs the right product IDs.

### Not tested

- A real setup with the new code on a device from GOG or Epic, and a first Steam download.
- A real wrong build on a device, a game update that changes the build, and switching accounts.
- The Thor.

### Not done

- `sources[]` and `runnerProfiles[]` from R11: the recipe's existing `steam`, `unity`, `embed` and `macos` fields still do that job. Phase 8 decides per recipe.
- Local PC import, and GOG's Linux installers (Phase 5).

### Next

Phase 3, device compatibility.

## Phase 3: device compatibility (2026-12-15)

### What changed

- **Device profile** (`device/DeviceProfiles.kt`): model, chip, Android version, GPU, driver build, Vulkan, OpenGL ES, memory, screen, WebView. Kept on
  the device, read again after a system update. What can't be read stays "not known".
- **Graphics probe** (`tools/gpu-probe`, `libgpuprobe.so`): asks the Vulkan and OpenGL ES drivers directly, as its own process with an 8-second idle limit.
- **Rules** (`assets/compatibility.json`): typed facts only. `tools/port_needs.py` fills in the Android version, CPU types and graphics each port's
  release APK declares. Graphics needs, known problems and device tests are written by hand, each with its evidence or date.
- **Resolver** (`device/Compatibility.kt`): tested, meets requirements, may not work, not known, can't run. Only a need of the exact release being
  installed, or of PortHub's own runners, can block. Anything else is advice, and unknown never blocks.
- **Before a download:** set up, download, build and install stop a blocked game with the reason, and ask once about a doubtful one. The answer is
  remembered until the warnings or the firmware change. An installed game keeps its Play button.
- **First-run guide:** four pages, can be skipped, resumes where it was closed. "Done" is kept apart from the app version. Existing users get one note
  on Home instead, and can check again or run the guide again from Settings, or copy the device details (no serial numbers or accounts).
- **Driver policy** (`DriverPolicy`): the order of precedence, always falling back to Android's driver. No runner can load another one yet, so no choice is shown.

### Tested

| Check | Result |
|---|---|
| Unit tests | 139 pass, 12 new |
| Port needs | 108 of 108 release APKs read. The 7 recipe notes that name an Android version all agree |
| Probe | Retroid Pocket 5: Adreno 650, Vulkan 1.1. AYN Thor: Adreno 740, Vulkan 1.3. Android 10 and 16 emulators |
| Android 10 emulator | Guide resumes after closing, finishes, and stays away after an update. Existing-user note shows. Offline: a doubtful game asks first and a blocked one says why, with no Set up button |
| Android 16 emulator | Installs, starts, probe works |
| Lint | The 4 old Android 8 errors in `ApkInstaller.kt` remain; none new |
| Retroid | Release build installs over Phase 2 and starts; accounts and games kept; the note shows |

### Not tested

- The guide with a controller, and the Device section in Settings, "Run setup again" included.
- A real firmware update. The app on the Thor (only the probe ran there).
- A block by a port's newest release online; the unit tests cover the rule.

### Not done

- Importing drivers, safe mode and a "last working" setup: Phases 4 and 7.
- Updating the rules without an app update. The spec allows bundled rules only, and a signed update channel needs its own decision.
- DataStore: the guide's state is in SharedPreferences, like the rest of the app.
- Controllers and Vulkan limits aren't in the profile, because no rule uses them.

### Next

Phase 4, the setup state machine and bridge.

## Phase 4 checkpoint (2026-12-16)

**Implemented**
- Setup journal (`setup/SetupJournal.kt`, one file per recipe in `files/setup`): step, status, store build, package, signer and
  an app that's built but not confirmed. Set up and Build again use it. A setup cut off with PortHub's process is marked
  interrupted; Home and the game page offer to continue. The player starts it, since it can need Android's dialogs.
- Readiness (`Readiness.of`): an installed app alone is never "ready". Play is never taken away because of it.
- A built Unity game whose install went unanswered is installed next time if the recipe, game build, account and PortHub are
  the same and its SHA-256 matches.
- Downloads are checked against GitHub's SHA-256 when it lists one, and against the recipe's package name.
- Bridge protocol 1 (status only) with the Unity runner as pilot: `docs/port-bridge.md`.
- Seven recipes got `portSteps` and lost the 1-Click label; a unit test keeps it that way.

**Verified**
- 147 unit tests.
- Android 10 emulator: PortHub killed during setup, then Home note, game page and Continue; Cancel; failure, then retry.
  The "getting the game files" interruption used a hand-written journal file.
- Android 10 emulator: the bridge answers the PortHub named in the app, and refuses a wrong certificate, another host and no host.
- Retroid: the release build installs over Phase 3 and starts.

**Not verified**
- The gate on a real game (Darkwood on the Retroid): rebuild, cancel, unanswered install, continue, saves unchanged.
- `running` while a game is open; `ran` after a minute; a digest mismatch; Hades' save tools after the shared trust check.
- `check_recipes.py` after the recipe edits: stopped by GitHub's hourly limit.

**Not built, by choice**
- Save listing, import and export, settings and mods over the general bridge. Saves come with Phase 6, settings and mods
  with Phase 7, so each is made against a real use. Hades' own save provider still works as before.

Emulator note: v7api29 can start apps with a 16 MB heap, and PortHub then crashes loading its catalog. As root:
`stop; setprop dalvik.vm.heapgrowthlimit 256m; start`.

## Phase 5: in progress (2026-12-16)

**Implemented**
- GOG Linux downloads (`gog/GogInstaller.kt`, `GogClient.downloadLinux`). GOG's Galaxy downloads have no Linux builds (checked
  in its public data for Silksong, Prison Architect, Stardew Valley, Darkwood and Enter the Gungeon): each has one installer
  script with a zip at the end. PortHub reads the zip's index with range requests and fetches only `data/noarch/game`. The
  script is never run or stored. Files already right are kept, broken connections carry on, each file's CRC-32 is checked.
- Recipes that need a Linux build are offered for GOG copies (Enter the Gungeon, Darkwood). Epic stays Windows only.
- "Verified" counts for the store it was tested with (`verifiedStores`, Steam by default). GOG and Epic copies show Unverified.

**Verified**
- 154 unit tests; the installer tests use made-up files laid out the way heroic-gogdl reads GOG's installers.
- Retroid: the release build starts and reads the GOG library.
- Retroid, with the maintainer's own GOG copy of Enter the Gungeon (build 52808885701057069): Set up downloaded the Linux build,
  built and installed the game, and it plays. Its first save went to `PortHub/Enter the Gungeon/Saves`.

**Not verified**
- Cancelling and continuing a real GOG download (not confirmed either way).
- Darkwood's GOG copy: the maintainer skipped this test on 2026-12-16, so it stays Unverified. The Phase 4 checks on a real game
  (declined install, rebuild, game open) are still to do with it.
- The same Windows game from two stores: needs a game the maintainer owns twice.

**Limits**
- Installers in several parts, and DLC sold with an installer of its own, aren't downloaded.
- GOG's whole-installer MD5 isn't checked, as the whole installer is never downloaded. HTTPS and the CRCs stand in for it.

**On hold**
- Silksong: no Steam or GOG Linux copy to test with.

## Phase 6: in progress (2026-12-16)

**Implemented**
- Manual sync (`saves/SavePlan.kt`, `saves/SaveSync.kt`): compares SHA-1 of the device's file, the cloud's file and the last
  synced state. One side changed: that side is copied. Both changed, or different and never synced: the player picks.
  All of a game's files go the same way, because games split one save over several files.
- What gets replaced is backed up first, on either side (`PortHub/<game>/Save backups/<recipe>`), and can be restored in
  the panel. Downloads are checked before the first file changes; a cut-off one is undone next time, unless the game was played since.
- The cloud is listed again before anything is written and after an upload. Part uploads are reported as such.
- Last synced state is kept per Steam account, game, recipe and installed app.
- SYNC on the game page opens the panel from V7 page 31: last synced, Sync now, Download from Steam, Upload to Steam, Backup
  history, Import / export local save (a zip). Download and Upload warn before replacing the only copy that changed. The
  conflict pop-up follows page 33: pick a card, nothing is picked at first. Nothing syncs by itself.
- Differences from the pictures: the four smaller buttons sit in pairs and the pop-up's two buttons side by side, so they fit the
  Retroid's low screen. The pop-up says the replaced save is backed up, as the kept one isn't copied.
- Shared panel parts are in `ui/Panel.kt`. Screenshots with made-up data: `androidTest/PanelShots.kt`.
- Hades no longer imports cloud saves on its first install. It keeps its own import, export and restore.
- Upload transport with JavaSteam 1.8.0 (batch, file, commit, finish). GameNative's `SteamAutoCloud.kt` (GPL-3.0) was read for
  the order of the calls; no code was copied.

**Uploads are off by default** (`SaveSpec.upload`). A game gets them once a save sent from Android has loaded on a PC: so far only
Enter the Gungeon. On 2026-12-22 the maintainer asked for Megabonk and Hades too, before such a round trip: see docs/v8-progress.md.

**Verified**
- 170 unit tests. The 16 for sync use a made-up cloud: first sync, never-synced copies, same size, wrong clocks, cloud changing
  midway, part upload, damaged download, missing files, cut-off download, restore, one-way requests, export and import, bad zips, unreadable record.
- Android 10 emulator at the Retroid's screen size: the new panel, conflict pop-up and backup list drawn with made-up data and
  compared with the plan's pictures.
- Retroid: the release build installs over Phase 5 and starts.
- Retroid, with the maintainer's own Steam account and Enter the Gungeon (2026-12-16): Sync now copied the cloud's saves over a
  newer, never-synced save on the device. The replaced save's backup has the MD5 it had before, and the game opened afterwards
  and ran with the new saves in place.
- Retroid, real Steam Cloud, with the maintainer's OK (2026-12-16): a temporary build sent a changed copy of one old Gungeon
  backup file (`SlotA.backup.52h52m`, 202 KB), listed and downloaded it again with the right SHA-1, then did the same with the
  original. Name, time and platform mask stayed as they were, and the game's three other cloud files didn't change. This tested the
  transport (`SteamCloudSaves.upload`), not Sync now's upload path. The test code isn't in the repository.
- Round trip with Enter the Gungeon's real save (2026-12-16): Sync now sent it from the Retroid with the old cloud copy backed up,
  Steam's log on the PC shows it downloading the file, and the maintainer confirmed it loads there.
- A first try seconds earlier stopped before sending anything: the game was still closing and wrote its save during the sync.
  The last check caught that, but the bridge had said the game wasn't open. It read `/proc`, which release apps most likely
  can't (not proven). It now asks Android for the app's own processes. Android 10 emulator: right answer for never opened,
  open, in the background and closed. Games built before this need Set up again to get the fix.
- Retroid: the maintainer looked at the redrawn panel and approved it (2026-12-16).

**Not verified**
- Uploads of several files at once, and big files sent in blocks.
- Cancel, Restore, Export and Import on a device; the panel with a controller. Offline, quota, full storage, switching accounts.

**Limits**
- The panel's buttons are greyed out until the game is closed: it looks once a second while it's open, and the same check runs
  again right before saves are touched. A save written in the last 5 seconds also holds them back. Ports that can't say whether
  they're open (no bridge, or one from before 2026-12-16) unlock when the player taps "I've quit the game".
- Saves the cloud has no file for yet (a new slot) aren't sent, and the panel doesn't mention them.
- Hades wasn't part of the two-way sync until 2026-12-22 (docs/v8-progress.md).
- Steam has no lock PortHub can take: a PC saving in the moment between the last check and the upload isn't noticed.

## Phase 7: settings, drivers, mods, touch (in progress)

**Implemented**
- Cog after SYNC on the game page, for every store. It opens Game settings (V7 pages 32 and 34) in place of the page: tabs with an
  underline, label above a full-width row, "Applies on next launch", Reset profile, Done. L1/R1 change tab, B goes back.
- A tab without anything to offer isn't shown (page 32 allows that).
- `settings` in `recipes.json` (version 1): options with fixed choices, applied through the launch intent. Only the extras
  `porthub_touch`, `porthub_layout` and `porthub_pad_mouse` may be set. In use: touch overlay for Gravity Circuit and Boneraiser
  Minions, controller-as-mouse for VA-11 HALL-A.
- `ports/GameSettings.kt` keeps what was chosen per recipe, apart from what the port was last started with. The home-screen app has
  its own copy of the settings, so the page offers to update it.
- Mods (`ports/ModFolder.kt`): every mod in the game's Mods folder with an on/off switch and, when it has a `config.json`, its options. Off moves
  the mod to `Mods (off)` next to it. Options are written to the mod's own file; the first version is kept and can be put back. Set up again
  keeps both. Stacklands and Stardew Valley (`mods.dir` in the recipe). Tested 2026-12-16 on the Retroid with Stardew's SMAPI mods and a test
  mod: switch, options and restore, all kept after PortHub restarts; Stardew runs with the changes. Slay the Spire 2's bundled mod is in the
  list with our fixed fork (not released), switched off at first because the game warns about any mod. Not tested: Stacklands.
- Saves: manual only, always ask, backups, import and export. Advanced: set up again, clear the build cache, export a report
  (device, port, settings, last log, without Steam ids and email addresses).
- Graphics tab for Mono Unity games: frame rate limit (30, 60) for Enter the Gungeon and Darkwood, resolution (720p, 900p) for
  Darkwood. PortHub sends the numbers over the bridge (`configure`), the game's app keeps them, so they also count from the home
  screen, and passes them to the patched game before the engine starts. The patcher reports which ones reach a game
  (`setting:` lines) and only those are offered. An app built before this asks for Set up again.
- Driver library (`device/DriverRegistry.kt`, `DriverPackage.kt`), from Settings or a game's Graphics tab. It takes AdrenoTools
  packages (zip with `.so` files and `meta.json`), refuses other architectures, folders, newer Android versions and oversized files,
  and adds a driver only after `libgpuprobe.so` had it fill a buffer on this GPU in a process of its own. Tested again after a system
  update. Default for all games, or per game; Android's own unless the player changes it. No driver is shipped or recommended.
- Only the macOS runner's games (Hades II) can use one. The Unity games draw through Unity's own code, which isn't hooked up, and
  Darkwood is 32-bit while the packages are 64-bit. PortHub never puts a driver into apps it didn't build.
- If a start with a driver crashes, the game uses Android's own from then on, until the player asks to try it again.
- Safe mode: one start without PortHub's settings and driver, from Advanced or from the notice after a failed start. Files, saves and
  the settings themselves stay. It can't turn mods off.
- The macOS runner skipped lazily allocated memory, which made Hades II crash with Turnip.
- Touch controls (`tools/bridge/touch`, plain Java used by both PortHub and the games' apps): layouts, presets, an editor in the Controls
  tab, and a quick menu in the game with opacity, editing, layouts, a way to the game's page in PortHub, and Exit. They're drawn in a
  window of the game's own activity, so they need no permission. Input is let go on pause, focus loss and while the menu is open.
  They hide while a controller is connected, unless the player says otherwise.
- Every runner PortHub builds now has them: macOS, Unity (except Stacklands, which keeps its own touch mod), Keep Driving,
  Into the Breach and Hades. The default layout is `Standard gamepad` (Xbox-style: A/B/X/Y, sticks, D-pad, shoulders, triggers,
  Select/Start and the PortHub button). Unity games receive synthetic gamepad/touch events; the native runners merge the
  virtual pad into their physical controller state.
- The soft keyboard opens only when a game's text field asks for it: Unity through its `TouchScreenKeyboard`, and Into the
  Breach through `SDL_SetTextInputRect` (called by `TextInput::Start`; `SDL_StartTextInput` at boot only enables text input).
  A hidden 1x1 transparent `EditText` in the game's own window feeds backspace/Enter and committed text; it is never shown
  for gameplay, menus or the touch overlay. There is no keyboard and mouse preset.
- The quick menu has no cloud sync: Hades II has no synced saves, and sync needs the game closed.
- On a short sideways screen the editor's options sit beside the layout instead of under it, so the whole layout stays in view.
- Grid art is never cropped: covers are 2:3, and art of another shape is shown whole over a blurred copy of itself. Art that
  doesn't load is replaced by the game's name.

**Verified**
- 192 unit tests. Android 10 emulator: all tabs drawn in portrait and compared with the pictures; on Gravity Circuit's page, a
  choice is kept after a restart and can be reset, L1/R1/B and the D-pad work, and the report is written.
- Library covers, grid and Discover with real Steam art.
- Retroid, with a Darkwood test app patched on the PC: 1280x720 at 30 fps measured when asked for, 1920x1080 at 60 otherwise; touches land
  right at 720p. 45 fps isn't offered (it ran at 60), nor 540p (Darkwood's menus run off the screen).
- Retroid, release build: Home's art, and Darkwood's Graphics tab asking for Set up again.
- Emulator: the bridge keeps values in range, refuses others, and answers "none" for a game patched without settings.
- Retroid, real Set up of Darkwood and Gungeon with the rebuilt patcher (2026-12-16): both apps list the settings, the log shows
  Darkwood starting at 1280x720 and later 1920x1080, and both games' saves are in place. Reported working by the user, not in the
  logs: the frame rate limit in both games, starting from the home screen, sync greyed out while Gungeon is open, and the fitted art.
- `libunityprep.so` rebuilt on 2026-12-16 by `unityprep-android.yml` (run 49659707755, commit `419d765`: `main` plus this
  `Program.cs`). Run on the Retroid on Darkwood's and Gungeon's code, it gave the same log and file sizes as the PC patcher.

- Retroid, release build, with Hades II in a test app: Turnip 26.0.0 draws the main menu at 60 fps with level memory use; a safe start
  uses Android's driver and the next one Turnip again; a start killed after 3 seconds is reported, the next one uses Android's driver,
  and sending the driver again brings Turnip back. Both Turnip packages are accepted, the Qualcomm 840 one is refused (needs Android 15).
- Emulator: the driver library, the failed start notice and the Graphics and Advanced tabs, compared with the pictures.
- Retroid, Hades II in a test app with the touch controls: menus, a new game, moving and attacking with two fingers at once, 60 fps
  throughout; quick menu, dragging and resizing a button, switching layouts, hiding the controls, and Exit. Input is held back while the
  menu is open, and a stick held while leaving the game isn't stuck afterwards. Hidden by default there, because of its built-in controller.
- Retroid: PortHub opens a game's page when asked for by its package name (tried with Gungeon's).
- Emulator: the editor in both orientations, compared with the picture; dragging, selecting and testing. Damaged and unsafe layout
  files are refused.

**Not verified**
- Touch controls on a game set up by PortHub itself, saving from PortHub's editor, importing and exporting layout files, switching
  between touch and a controller while playing, and a phone.
- The new runner touch/keyboard hooks (Unity, Keep Driving, Into the Breach, Hades) on a device: host tests and builds are green
  (319 tests, 0 failures, 4 skipped).
- Driver and safe mode through PortHub's own screens on a device, gameplay with Turnip, the Thor, the retest after a system update, and
  safe mode in the Unity games (they need Set up again first).
- That the three Controls options change the running games; the mods list with real mods; clearing the cache; GOG, Epic and
  console art.

**Left**
- Device validation of touch controls and the soft keyboard in each port.

## Phase 8: recipe migration (paused 2026-12-22, resumes after V8.1, see `v8-progress.md`)

The record for each recipe is [recipe-migration.md](recipe-migration.md).

**Changed**
- `StartSpec` (`start` in a recipe) starts someone else's port at an activity with plain extras. With `needsFileAccess` the port opens
  from its own icon until it has file access, because only its first screen asks for it.
- `companions` names recipes whose app a port runs in. Set up installs the missing ones; Play opens a companion that has no file access yet.
- DOOM 3 and Quake 4 go to `diii4a/doom3` and `diii4a/quake4`. idTech4A++ reads those by default now; PortHub copied to `diii4a`, where
  a fresh install doesn't look. A game already copied to the old folder has to be set up again.
- File checks for 13 recipes that had none, and a longer one for Prototype, so another game's download is refused before it is copied.
- Cave Story+ uses Steam's `legacy` branch and opens the folder picker on the port's folder. Stardew Valley is Semi-auto now.
- The device profile knows the processor's features, and a rule can name one that a release crashes without (Selaco). It only warns.
- Port APKs of 24 MB and more download in 8 MB pieces over eight connections (`PartDownload`), because GitHub limits each connection. A server
  that can't send pieces still gets one request. On the Retroid the 570 MB Classic Core took 21 seconds; over one connection it took over ten minutes.
- `defaults` in a recipe adds a small settings file that isn't there yet (DOOM 3's controller buttons).
- The saved profile now holds its version. It never did, so a newer PortHub would have kept using an old profile.

**Verified**
- 211 unit tests. Retroid: PortHub's answer about another app's file access agrees with Android's for 9 installed apps.
- Retroid: the release build installs over the last one and starts.
- Retroid, clean Set up from Steam of Deus Ex and Alabaster Dawn, with Play from PortHub. Alabaster Dawn starts by itself after file access is allowed.
- Retroid, clean Set up from Steam of FTL, Vice City and Cave Story+, each played a little. Selaco sets up but its release crashes on
  this chip, and its page now says so.
- Retroid: Stardew Valley plays. PortHub had copied the whole game folder, and the DLLs Cinderbox doesn't expect crashed it at start.
  `data.remove` in a recipe deletes such leftovers on Set up. Its Steam saves download and load.
- Retroid, Set up from Steam of Fallout, Fallout 2, X-COM, both Serious Sams, GTA III and Jedi Knight, each played a little. All but
  GTA III load a save after a restart; GTA III's first save needs a longer play.
- Fallout 2 could never finish downloading: DepotDownloader makes every depot's folders first, and one of them has the name of another
  depot's file. `SteamDownloads.clearFolders` removes such empty folders before the first file is written.
- Jedi Knight's file check and start screen were wrong for Steam's copy. An app with two icons needs `start` in its recipe.
- Slay the Spire 2: the fixed fork is released (`porthub-2`) and passes a clean Set up on the Retroid, so it's 1-Click.
- Game versions: a recipe can list Steam branches its port supports (`steam.versions`). The player picks one under Settings > Advanced
  and presses Switch; the choice is kept, and a version Steam has withdrawn falls back to the recipe's own. Switching deletes the other
  version's unchanged files from the shared folder. Only Slay the Spire 2 has it. Tested both ways on the Retroid.
- A setup started while Steam was still listing the library gave up after three timeouts and said "Cancelled". It now tries ten times, and
  says Steam didn't answer.

**Not verified**
- Set up, start and play of the other 14 changed recipes; sound, saves and updates in the five games that run.
- Half-Life, Counter-Strike and Team Fortress Classic can't be set up at the moment: since 2026-12-16 00:59 UTC Xash3D's rolling release has no Android app.

### Downloads on the SD card (2026-12-16)

Accounts > "Download to the SD card" (off by default, shown only with a card). `GameFiles.settle` fixes a download's place before it starts;
existing downloads stay put, and a download whose card is gone starts again in internal storage. Hades 1 always stays internal (its app reads
the download through a provider). Ports' own copies still go to internal storage. Tested with Torchlight on a 128 GB exFAT card. Not tested:
pulling the card during or after a download, GOG and Epic downloads, Unity builds, and Hades II (its files are moved) from the card. 215 unit tests pass.

### Semi-auto games (2026-12-16)

Slay the Spire's port was tested too, then dropped. Endless Sky, Starbound and Morrowind pass a Set up on the Retroid (evidence in `recipe-migration.md`). The steps now say what Android's file picker calls
internal storage, which is the device's name (`withStorageName`). Phases 0-8 so far were merged into `main` the same day without a release (PR 7). 219 unit tests pass.

Morrowind's download always stalled on an SD card: JavaSteam 1.8.0 writes a depot's file list unbuffered, a few bytes per write (over 3 minutes for
983 KB, past the 2-minute stall limit). The build now points `DepotManifest.saveToFile` at `ManifestFile`, which writes it in one go, and fails if a JavaSteam
update changes that method. A skipped optional depot is no longer named as the reason for a stall.

### Fixing a port on the device (2026-12-17)

A recipe can carry small fixes for the author's APK (`apk.patch`): the SHA-256 of the exact release, byte changes of the same length in one
stored file, and optionally a dex with replacement classes (`assets/ports/`). PortHub downloads the author's own release, checks it, applies
the fixes on the device and signs it with its own key. Nothing of the port is hosted here. If the author changes the release, Set up stops.
The three Prince of Persia ports use it; `recipe-migration.md` says what is fixed and what was tested.

### Putting the files into a port's own storage (2026-12-17)

Some ports share their private folder with Android's file picker. For those (`"mode": "saf"` with a `safHint`), PortHub opens the picker right on
that folder; the player taps "Use this folder" once, and PortHub copies the game into `target` below it. Later setups don't ask again, and files
that are already there aren't copied twice. Valheim (ValDroid) and RimWorld (RimDroid) use it, so nobody signs in to Steam inside another app.

When a release holds several builds of the same version ("port-0.3.4.apk", "port-0.3.4v5.apk"), PortHub now takes the latest fix; it took the first.

A Steam download that gets nowhere for two minutes before its first byte is now tried again, up to three times. RimWorld 1.6 showed both causes:
Steam's servers answering 503 for an old build's file list, and thousands of new folders on an SD card at 33 ms each (over 4 minutes in all).
The retry itself hasn't been seen on a device yet: the run with it in went through at the first try.

### Files a port imports itself (2026-12-17)

Barony's port wants one ZIP made on a computer. PortHub now makes it on the device (`zipAs`, with `exclude` for files the port doesn't read), so
it moves from Manual to Semi-auto. The port unlocks a DLC pack when its file `dlc.unlock` names it. PortHub writes that file only with packs Steam
confirms with an ownership ticket (`ownedDlc`, `SteamManager.confirmedOwned`). If Steam doesn't answer, the packs stay locked and Set up says so.
Tested with no packs owned; the file with an owned pack hasn't been tested.

A staged folder can stay on the SD card with the download (`besideDownload`), so a 5 GB game doesn't have to fit in internal storage.

Barony's 13,752 small files download at about 1% a minute to an SD card and in about 6 minutes to internal storage.

### DirectX files (2026-12-17)

Oblivion's and Skyrim's (Skyrim_Android) ports read Windows DLLs the games don't bring (`d3dx9_27.dll`; `d3dx9_42.dll` and
`X3DAudio1_7.dll`). A recipe names them in `data.directX`, each with its cabinet in Microsoft's June 2010 DirectX package.
Set up looks in the game's own download first (Oblivion's has the whole package); else it downloads only those cabinets from
Steam (app 228980, depot 228990, the player's own sign-in). It unpacks the DLL (`Cabinet`, `Lzx`) and puts it next to the game.
Tested on the Retroid: the Steam depot route, and Oblivion's DLL is byte for byte Windows' own. PortHub ships none of them. `CabinetTest` compares each one with Windows' own
copy when the PC has Steam's package; elsewhere those two checks are skipped.

Save sync follows a game folder that was staged on the SD card (`DataPlacer.savesDir`).

### ES-DE shortcuts (2026-12-21)

Settings > "Export for ES-DE" lets the player choose ES-DE's system folder (usually `ROMs/ports`, or `ROMs/androidgames`) and writes one
`<Game>.app` text file per installed PortHub app with the Android package name (or `package/activity` for recipes with a `start` activity).
ES-DE reads `.app` via `%ANDROIDAPP%=%FILEINJECT%`; `.steam` files are different (Steam App IDs for GameNative/GameHub Lite/WinNative).
Shared-runner games (`recipe.launch`, e.g. LÖVE/Butterscotch/RAL) export their home-screen app package when installed and are reported as
skipped otherwise. Existing shortcuts of the same name are overwritten; the chosen tree is remembered when Android grants persistable access.
`EsdeExportTest` covers naming, sanitization, activity, deduplication and collisions; 326 unit tests pass.

### Steam downloads to an SD card (2026-12-17)

JavaSteam 1.8.0 makes up to 50 files their full size before their data arrives. An exFAT card writes every one of those bytes as a zero, so
Kingdoms of Amalur's six archives (39 GB) were all being zero-filled at once. On an AYN Thor, Android's system process hung for over a minute
and restarted, which closed PortHub (18:56 to 18:59, from the watchdog records).

Downloads to a removable card now go through `SlowCard`: a new file grows as its chunks arrive, chunks are put in order (Steam lists them in
none), and writes take turns, are flushed every 8 MB and leave the card a pause that grows with how slow it is. `PacedWrites` in
`app/build.gradle.kts` points DepotDownloader's calls there, and fails the build if a JavaSteam update moves them. Downloads to internal
storage are unchanged. GOG and Epic downloads don't go through it.

Tested on the Thor with the same game: 30 minutes at 6.2 MiB/s (the first attempt stopped after 33), the system process answering within 0.4 s
throughout, and all 7 finished files identical to a good copy. Stopping and continuing kept the finished files, brought a half-downloaded archive
back to size and went on, with the card down to 3 MB/s for part of it. The whole 48 GB hasn't been downloaded in one go.
