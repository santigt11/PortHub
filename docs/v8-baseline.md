# V8.1 Gate 0: baseline (2026-12-22)

What PortHub already has, measured against the V8.1 specification, and the order to build the rest in. Everything here comes from
reading the code and running its checks on the build computer. No device was used.

## State when measured

| | |
|---|---|
| Commit | `ebb149e` on `claude/v7`, nothing uncommitted. It holds everything in `main` (`cdbab2d`) and is ahead of it |
| Released | 0.4.2 (versionCode 46) |
| Android | minSdk 26, target and compile 36 |
| Builds | `debug` (arm64 and x86_64, for emulators) and `release`. Releases are built with `porthub.deviceOnly=true`, so arm64 only |
| Signing | Releases use the build computer's debug key |
| Unit tests | 271 in 47 suites, all pass |
| Release build | Builds. The Hades runner inside it is older than pull request 26, so `package_probe.py` has to run before a release |
| Lint | Since 2026-12-24 no errors, and the CI build fails on new ones. Before: 13 errors, 132 warnings. Four errors are real, see "Android 8" below. Four are false alarms (`TouchOverlay.java` checks the version first), four are in screenshot tests, one is a state read in `LibraryScreen.kt` |
| Recipe check | 105 of 106 downloads found, 29 recipes skipped. `acb-android`'s repository is gone from GitHub (404) |
| CI | Two workflows, both started by hand: the recipe check and unityprep. Nothing builds or tests PortHub |
| Catalogue | 135 recipes and 440 extra entries, plus OpenPortsGames at run time |

## Faults found

| Fault | Where | Effect |
|---|---|---|
| **No way in without an account** | `MainActivity.kt`: `screen == "accounts" \|\| firstRun` | With no store account and no console backup, PortHub always shows the accounts screen, which then has no Back or Done. Skipping the guide leads there too. V8.1 blocks a stable release on this |
| **Android 8 crash** | `ApkInstaller.signedByOtherKey` | Uses Android 9 signature fields without a version check. Setting up a game whose app is already installed should crash on Android 8.0 and 8.1. Not reproduced |
| **File name from another app used as a path** | `Backups.addFile` | A picked file that has to be copied keeps the name its provider gives. A name with `../` would be written elsewhere in PortHub's private storage, and a second file with the same name replaces the first |
| **Folder prefix match** | `Backups.dropUnlisted` | Removing the folder `Games` keeps the games of a removed `Games2` listed until the next scan, because paths are compared by their beginning |
| **Dead port** | recipe `acb-android` | Set up fails, since its repository no longer exists |

The Android 10 startup crash (issue 5) and the blank GOG sign-in were fixed in `42533c5` and are not repeated here.

## Status by section

Done: works and has tests or a device record. Partial: a usable part exists. Missing: nothing yet. Blocked: needs a decision.

| V8.1 section | Status | What exists | What's missing |
|---|---|---|---|
| 01 Scope | Partial | Native first, no root or ADB, saves kept | Guest mode, above |
| 02 Architecture | Partial | Services in one process (`PortHubApp.kt`), engine code in `ports/` and `tools/` | One Gradle app module; `Actions.kt` (1,496 lines) runs every kind of setup itself. No provider layer |
| 03 Identity | Partial | `StoreProductRef`, `BuildRecord`, recipe aliases, name matching. Several recipes can serve one game, with a chosen one kept in `Shelf` | No game or edition id: the same game from two stores is two entries, joined only by name. No database |
| 04 SDK contracts | Partial | Provider interface and its tests (`providers/`); recipe schema version 6 and `tools/check_recipes.py`; the bridge has its own protocol | Validate, migrate and roll back as provider steps; manifest contract; CLI |
| 05 Vault | Partial | See "Local import" below | PC games from local files, archives, result states |
| 06 Lifecycle | Partial | `SetupJournal` survives restarts and marks cut-off setups; `Readiness`; hashes for GitHub APKs; a build waiting for Android's dialog is reused | The job list is in memory only. No queue, pause or limit on setups at once, no metered network choice. Copies go straight into the target folder, with a marker for unfinished ones |
| 07 Architectures | Partial | Device profile with CPU types, features, GPU, Vulkan; port needs read from 108 APKs | PortHub's own release is arm64 only, so it can't be installed on ARM32-only devices. Guest type isn't recorded |
| 08 Resolver and graphics | Partial | `CompatibilityResolver` explains blocks and advice; driver registry with tests, safe start, resolution and frame rate settings | Choosing between runtimes of one game; last good settings |
| 09 Upstream reuse | Partial | Credits, third-party notices, vetting rules, pinned hashes for Unity and FMOD | Licence and revision per recipe |
| 10 Accounts | Partial | Tokens sealed with the Android Keystore; sign-in failures explained; GOG Linux installers unpacked without running them | Local use without an account |
| 11 Library and setup | Partial | Favourites, recently played, Discover, controller focus, a guide with Skip that stays away after updates | Skip doesn't reach home |
| 12 Storage and updates | Partial | SD card downloads, build cache size and clearing, app updates over Android's signature check, one list of all storage used, going back to the previous game app | Channels, signed release data |
| 13 Saves and bridge | Partial | Bridge protocol 1, checked by certificate both ways; Hades' save provider; exports and imports with limits | Saves through the shared bridge; settings schema |
| 14 Cloud saves | Done | Manual only, compares with the last sync, asks on conflict, backs up, undoes a cut-off download, tested | More games mapped; upload stays limited to Gungeon |
| 15 Controls and mods | Partial | Touch engine, editor and profiles; mods for three recipes | A shared mod adapter; second screens |
| 16 Community | Missing | Reports a player saves and sends | Reports by build and device, supporter channel |
| 17 Engines | Partial | Unity (Mono 32-bit, IL2CPP 64-bit), GameMaker and FNA through forks, macOS arm64, Windows x64 (Hades) | Shared provider for them |
| 18 Translation | Blocked | Box64 inside the IL2CPP and Hades runners | FEX and Wine need the maintainer's decision |
| 19 Existing games | Partial | Hades II, Gungeon, Darkwood play | Listed per game in `recipe-migration.md`. Hades I performance is on hold |
| 20 Bomb Rush Cyberfunk | Partial | 32-bit Mono from Steam, Verified | 64-bit trial, GOG builds |
| 21 Backlog | Partial | Recipe and catalogue data | Merged list without duplicates |
| 23 Tests | Partial | Good unit coverage of builds, saves, setup, archives | None for backups, guest mode or migration; no CI build |
| 26 Diagnostics | Partial | `CrashReports`: crashes, and Android's exit reasons from Android 11, shown at the next start. Setup errors kept per game | A shared log (79 separate `Log` calls now), rotation, correlation ids |
| 27 Consent and privacy | Partial | Reports are only copied or saved by the player. Steam ids and email addresses are removed | Tokens, user names, paths and addresses aren't removed; the crash report isn't cleaned at all; no choice of fields |
| 28 Gateway | Blocked | Nothing | Hosting, a GitHub App and a retention policy |

## Local import (LF0, finished)

- **What can be picked today:** console ROMs, disc images and Switch dumps, in watched folders or one at a time. A folder is taken as it
  is when it's picked on a console game's page.
- **What can't:** the files of a PC game. Every Steam, GOG or Epic setup goes through that store's downloader (`Actions.doDownload`).
- **Checks on local files:** SHA-1 for cartridge games, against the recipe's list, and only as a warning. `checkedBuild` returns early for
  backups, so none of the build checks run on them.
- **Reusable as they are:** `BuildInspector` (platform, Unity version), `BuildCheck.damaged` and `match`, `BuildPaths` and
  `DataPlacer.plan`. None of them needs a store.

| Store | What's recorded per file | Build id |
|---|---|---|
| Steam | SHA-1 and size, from the depot's file list | Manifest id per depot |
| GOG, Windows | Size, and a hash of GOG's list of download pieces. It isn't a hash of the file, so a local copy can only be checked piece by piece against that list | Build id and version |
| GOG, Linux | CRC-32 and size, from the installer | Installer version |
| Epic | Hash and size from the manifest, whose own SHA-1 is checked | Build version |
| Local | Nothing | None |

**Recipes that could take a local folder:** 82 available PC recipes copy or build from game files, and 76 of them have a file check that
would refuse the wrong folder. Without one: `openxray-stalker`, `re1996-android`, `classic-core-doom`, `opennevada`, `mnbtool`,
`oni-mobile`. Four need an exact build, because they patch or convert the game's program: `gravity-circuit-love`, `tunic-unity`,
`hades2-macos`, `megabonk-unity`. Hades is a fifth, through its own signed list.

**Archives:** GOG installers, save zips, drivers and Xbox images each check paths and sizes in their own way. A shared unpacker should
take its rules from `BuildPaths` and `SaveSync.import`, which has limits for both files and bytes.

## Migration map

There's no database. Everything is in preference files and JSON, so moving to game ids has to read these:

| Kept in | Keyed by | On migration |
|---|---|---|
| `game_files` (done, branch, home, placed, kept) and `builds/*.json` | `STORE:id`, or the target folder | Keep as the store product; add the game id beside it |
| `setup/*.json`, `installed` | Recipe id | Becomes the install record |
| `game_settings`, `drivers` | Recipe id | Unchanged |
| `shelf`, `play_history_v2` | `STORE:id` | Join entries of one game: any favourite counts, the latest time wins |
| `save-sync/*.json` | Per game and account scope | Don't touch. A wrong join here could mix saves |
| `backups`, `backups.json` | File path | Becomes an acquisition with its source |
| `gog`, `epic`, `steam` | Store | Unchanged, stays outside the providers |

Copy all of it before the first change, allow the migration to run twice without harm, and keep reading the old keys for one release.

## Backlog in order

**Gate 1, foundations**
1. **Done 2026-12-22, see `v8-progress.md`.** Guest mode: home without an account, for new and signed-out players, with tests.
2. **Done 2026-12-22.** The other faults above: Android 8, file names, folder prefix, `acb-android`.
3. **Done 2026-12-22.** Shared log with rotation and one cleaner for all reports (FGE-025), then the crash report on top of it (FGE-026).
4. **Done 2026-12-22.** A CI build with the unit tests, started by hand.
5. **Done 2026-12-22.** Release signing key (the current one stays) and update checks.
6. **Done 2026-12-22.** Game ids. Joined when read instead of migrated, see `v8-progress.md`.
7. **Done 2026-12-22.** Provider contracts: plain APK ports and Unity have providers, the other kinds are wrapped unchanged.
8. **Done 2026-12-22.** Forge Vault: local folders and zips for recipes with required files, checked before anything is copied.
9. Lasting jobs: queue, limit, pause, network choice, space check at each stage.
10. Runtime choice from the device profile, and regression tests for the 32-bit Unity games (seven since Slime Rancher).

**Gate 2:** Unity, macOS and Hades behind providers (**done 2026-12-23**); Bomb Rush Cyberfunk trial; storage list and rollback; report screen and queue; saves
in the shared bridge.

**Gate 3:** GameMaker, FNA and native templates; shared mods; community reports; gateway; Supporter Preview.

## Decisions needed

1. **Signing key.** *Decided 2026-12-22: keep it.* Releases carry the debug key of one computer. Android refuses an update signed with a different key, so changing it
   needs a plan: key rotation works from Android 9, and older devices would have to reinstall. Until then that key needs a backup.
2. **ARM32-only devices.** Six Unity games already run as 32-bit apps, but PortHub itself doesn't install there. Whether its libraries
   allow a 32-bit build hasn't been checked.

## Not checked
- No fault above was reproduced on a device or emulator; they come from reading the code.
- `lint` ran on the debug build only.
- Licences per recipe weren't reviewed. That belongs to the legal review, and to each port before it changes.
