# Backlog

## Cloud saves beyond Steam (asked for 2026-12-23)

Both use the engine that Steam's sync has now (`SaveSync`, `CloudTransport`): only when the player asks, a comparison with the last sync, a choice
on conflict, backups, and nothing deleted. Syncing with a store stays free, as Steam's is.

**1. GOG: built 2026-12-23, uploads on for Darkwood only** (`gog/GogCloudSaves.kt`; `docs/v8-progress.md`, Gate 2, step 6).
- **Still needed:** the save uploaded for Darkwood loaded on a PC through GOG Galaxy. Other games' uploads (`saves.gogUpload`) each need their own test.
- **Mapped:** Enter the Gungeon, Darkwood, TUNIC, Ori DE, Bomb Rush Cyberfunk, Stardew Valley. **Not mapped:** VA-11 Hall-A (which of its files the
  port reads isn't checked), Hollow Knight and RimWorld (PortHub doesn't reach those ports' saves). **No cloud on GOG:** Slime Rancher.

**2. Epic: possible, put off until later** (decided 2026-12-23)**.** The way is known from Legendary (GPL-3.0).
- `datastorage-public-service-liveegs.live.use1a.on.epicgames.com/api/v1/access/egstore/savesync/<account>/<app>/`, with the sign-in PortHub has.
- Saves aren't plain files there: each upload is a manifest with chunks, like a game download. PortHub reads those (`EpicManifest.kt`) but
  would have to write them too. A game's folder is in its catalog entry (`CloudSaveFolder`, `CloudIncludeList`).
- More work, and few of the recipes' games are known to be on Epic with cloud saves. Which ones can only be seen when signed in; not checked.

Neither store documents this for others, so it can stop working. Their terms are part of the legal review.

**3. PortHub's own cloud saves, for supporters: an idea, nothing decided.** For saves that aren't tied to a store: ports whose store has no cloud
saves (Slime Rancher on GOG, local copies, console ports), and moving between two devices.
- Nothing that's free now moves behind it: syncing with stores, save backups, zips, import and export stay free.
- **Cheaper to start with:** the player's own storage (a folder that Drive, Nextcloud or Syncthing keeps in sync). No server, no accounts, no saves of
  other people to look after. It could be free, or the supporters' first extra.
- **On a server of ours:** needs an account or key per player, encryption on the device before upload, limits, deletion, a retention and privacy
  policy, a way to check who is a supporter that doesn't put a secret in the app, and someone to pay for and run it. V8.1 asks for the
  supporter check on a server, for revoking it, and for working offline. When support ends, saves must stay downloadable for a while.
- PortHub is GPL-3.0, so someone can build it without a check in the app. The server has to decide.
- Fits next to the Supporter Preview in Gate 3. Decide before building: which of the two, price or tier, storage per player, retention.

## Steam Cloud saves

Download-only sync is in (`steam/SteamCloudSaves.kt`, the cloud icon on a Steam game's page). A port gets
"Into <port>" once its recipe has `saves` (`cloud` prefix → `target` folder); otherwise saves are mirrored to
`PortHub/<game>/Steam Cloud/`. Debug builds can list a game's cloud paths:
`adb shell am start -n dev.porthub/.MainActivity --es porthub_cloud_list "413150,212680"` (logcat tag `SteamCloudSaves`).

Mapped (route 1, from the port's README/source): Selaco → GZSelaco (`%GameInstall%Save/` → `Selaco/savegames`;
save compatibility with the PC build not yet checked).

Games in the developer's account with cloud saves but no mapping yet, and the route for each:

| Game | Cloud path | Port | Route |
| --- | --- | --- | --- |
| Stardew Valley | `%WinAppDataRoaming%StardewValley/Saves/` | Cinderbox (no public source) | 3: auto-detect where it saves, or ask the developer |
| FTL | `%WinMyDocuments%My Games/FasterThanLight/ae_prof.sav` | Pocket Wormhole (PortHub fork) | 2: fork saves to `PortHub/FTL/saves` |
| Plants vs. Zombies | `user1.dat`, `users.dat` (no prefix) | PvZ Portable (PortHub fork) | 2: fork imports `PortHub/Plants vs Zombies/userdata` (its saves are in `Android/data`) |
| Hollow Knight | `%WinAppDataLocalLow%Team Cherry/Hollow Knight/` | Dual Souls (Darkaxt) | 3 or 4: it saves in its `Android/data` folder, and its own cloud sync is for Silksong only |
| Slay the Spire 2 | `profile1/saves/…` (no prefix) | StS2 Mobile (PortHub fork) | it syncs Steam Cloud itself; or 4 via its "Import Save" ZIP |
| Garry's Mod | `cfg/config.cfg` only | GDroid | not worth it |

Routes:

1. **Hand-map in the recipe** (`saves`), from the port's source or README, checked once on a device.
2. **PortHub forks save to a fixed folder** (`PortHub/<Game>/saves`), so mapping is uniform and reachable.
3. **Auto-detect**: after the port has run, look for files named like the cloud files in its shared folder and
   `PortHub/<Game>`, and offer to use that folder.
4. **Port's own save import**: pack the downloaded saves as the ZIP its "Import save" takes, with a step card.

Also:

- Two Slay the Spire 2 files (`profile.save`, `settings.save`) come back with no download URL; find out why
- Saves per game version: a game may keep separate saves for its beta, in another folder or another Steam Cloud path. Sync, backups and
  Import / export use one `saves` block per recipe, whichever of `steam.versions` is chosen. Before a recipe gets both, check where each
  version saves; if they differ, the block has to depend on the version. Slay the Spire 2 uses one folder for both, and its recipe has no `saves`.
  (another device holding them, or a quirk of the request).
- Upload (phone → cloud), with conflict checks against the cloud's timestamps and a confirmation, after
  download-only has proven itself.
- Ports that save in `Android/data/<app>` can't be written by PortHub (scoped storage) except through routes 2 or 4.

- **Port app downloads can't resume** (`ApkInstaller.download`): a dropped connection starts the file again, which hurts when GitHub is slow (75 KB/s on 2026-12-16, 95 MB took over 20 minutes). The progress line shows no speed or size either.

## 64-bit versions of the Unity games (issue 23)

**Problem.** Seven Unity games are built as 32-bit apps, because Unity's Mono player for Android is 32-bit only: Enter the Gungeon, Stacklands,
Bomb Rush Cyberfunk, Darkwood, Ori DE, Slime Rancher and Risk of Rain 2. They can't be installed on devices that only run 64-bit apps, such as
the Pixel 7 and later and the Galaxy S24 FE that issue 23 is about. The number of such devices grows. PortHub already says so on the game's
page and won't start the setup there. (Of the ports by others in `compatibility.json`, only aarcangeli's Serious Sam TSE is 32-bit only, and
there's another port of that game with 64-bit.)

**Route to try first: our own 64-bit Mono under Unity's 64-bit player.** Unity's 64-bit player (`Variations/il2cpp`, `libunity.so`) reaches the
game's code only through `libil2cpp.so`. The IL2CPP loader (`tools/unity-runner/il2cpp`) already replaces that library for TUNIC and Megabonk.
Here, a new `libil2cpp.so` would answer the same calls from a 64-bit Mono that runs the game's own C# files. Nothing of the game is converted
or shipped, and setup stays on the device.

- Unity's Mono source is public, mostly MIT, and its `build.pl` takes `--androidarch=aarch64` (branches `unity-2017.4-mbe` to
  `unity-2022.3-mbe` have Android scripts; the option was read in 2021.3 only). Never built by us; Unity ships no such build, so expect faults.
- The 2021.3 player names 229 il2cpp functions. 105 have a Mono function of the same name in the 32-bit player; 124 need writing. Same names
  don't prove the same behaviour.
- **Looked at 2026-12-23, Unity 2021.3.30 (Darkwood's), from files already on the PC:**
  - The engine's own C# files are the same in both players but for five, and those declare the same engine functions (names and parameter counts;
    3224 of 3224 in `UnityEngine.CoreModule`). So the files a game brings, or the 32-bit player's, look usable under the 64-bit player.
  - This player names 229 il2cpp functions; 137 have a Mono function of the same name and 92 don't. (Counted earlier as 105 and 124.) Many of the 92
    are small lookups, or for profilers and debuggers, which a game doesn't need.
  - `build.pl` for arm64 wants a Linux machine, autoconf and Unity's own copy of NDK r19c. Its settings can be used with another NDK. The
    garbage collector is a separate repository (`Unity-Technologies/bdwgc`, commit f0abb33). Runtime licence: MIT, some parts BSD.
- **Steps 1 to 3 done 2026-12-23**: Darkwood plays, saves and loads on the 64-bit player, and PortHub offers it as a second player (`docs/v8-progress.md`, `tools/unity-runner/mono64`).
- **Step 4 started 2026-12-23:** Bomb Rush Cyberfunk (2021.3.20), Slime Rancher (2019.4.29), Risk of Rain 2 (2021.3.45)
  Stacklands (2022.3.4) and Enter the Gungeon (2017.4.27) play on it too. Step 4 is done; step 5 (a phone that runs only 64-bit apps) waits for a test phone to be paired.
  Also check whether Ori DE stops at 30 fps: its recipe sets no `frameRate`. (Gungeon runs at 60 without one.)
- Every native library of a game needs a 64-bit version too: stand-ins, and `libmono-native`.

**Fallback: Unity's IL2CPP on a PC**, per game. Needs a Unity editor and a PC, and the result holds the game's code, so it can't be shared.
cyberhead-dev's Bomb Rush Cyberfunk port works that way (its APK and code aren't ours to use).

**Order.**
1. Build Mono for arm64 and run a small C# program with it in a bare app.
2. Bomb Rush Cyberfunk or Darkwood to its menu (both 2021.3, like Risk of Rain 2). The Retroid and the Thor run 64-bit apps, so no new
   device is needed until the end. Stop and report if the engine can't be started this way.
3. Picture, sound, controls, saves and speed next to the 32-bit app. Then list it as a second player (`unity.others`, Gate 1 step 10), 32-bit
   staying the default where it runs, and bring the setting that picks one.
4. The other games, by engine version: 2022.3 (Stacklands), 2019.4 (Slime Rancher), 2017.4 (Enter the Gungeon).
5. A check on a device that only runs 64-bit apps.

**Ori DE won't be solved by this.** Its Unity 5.3.2 has no 64-bit Android player at all.
