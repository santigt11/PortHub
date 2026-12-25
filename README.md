<img src="docs/brand/porthub-banner.svg" alt="PortHub" width="240">

# PortHub

PortHub is an Android app that finds ports for the games you own and sets them up for you. Sign in to Steam, GOG or
Epic (or add your own console dumps), pick a game, tap **Set up**, play. Grab it from
[Releases](https://github.com/PepePondo/PortHub/releases) (arm64).

| | |
| --- | --- |
| ![The library: every port for the games you own, with its store, setup label and save status](docs/screenshots/library.webp) | ![A game's page, ready to play, with its compatibility, installers and storage](docs/screenshots/game.webp) |
| ![Discover: new ports, one-click ports and collections](docs/screenshots/discover.webp) | ![Home, with the game you played last](docs/screenshots/home.webp) |

> **PortHub collects reports, but only the ones you choose to send.** You see everything in a report first, and nothing goes out by itself. [What we collect](#reports-we-collect)

## Why

There are hundreds of great Android ports out there, but every one wants its files from a different folder, in a
different format, with its own import steps. That's where most people give up. PortHub does that part for you.

What we stick to:

- **Your games, your accounts.** We download with your own store sign-in, or use dumps you made. PortHub never
  hosts, shares or downloads game files, ROMs or keys from anywhere else.
- **Native first.** Real Android ports, or routes that run close to native, like our Unity runner. Compatibility
  layers (Wine, Box64 and so on) are fine if we can make them seamless and close to native, with no fiddling with
  settings or containers. We're not trying to be a general Windows container app.
- **One tap if possible.** Download, install, place the files, launch, with nothing to pick. If a port needs a step
  of its own, we say so up front and walk you through it.
- **Everything on the device.** Copying, zipping, ISO extraction and conversion all happen on the phone. No
  computer needed, and nothing gets built on a server for each player.
- **Credit the devs.** Every port page shows who made it, the source and donation links. We use the developer's
  own release where we can, and only fork when we have to.

## Where the ports come from

| Source | What it is |
| --- | --- |
| **Community ports** | Ports made by their own developers, installed from their own releases. Most come from the [OpenPortsGames](https://openportsgames.com) catalog; `assets/extra_ports.json` adds ones from GitHub that aren't listed there yet. |
| **PortHub forks** | Community ports with small changes so they find the game and start straight into it ([full list](#what-we-built-or-changed-for-1-click)). They credit the original developer. |
| **PortHub's own** | Apps PortHub builds on your device from your copy of the game. The Unity runner plays Enter the Gungeon, Stacklands, Bomb Rush Cyberfunk, Darkwood, Ori, Risk of Rain 2 and Slime Rancher on Unity's own Android player, no port needed. Embed builds put your game inside a community port's APK (CelesteAndroid). |

Each port has a **recipe** that says which files it needs, where they go and how it starts (see
[Recipes](#recipes)). Community ports without one get a generic setup: install the APK and copy the game to
`Internal storage/PortHub/<game>`.

## How Set up works

1. **Download the game** from Steam (JavaSteam), GOG (Galaxy v2) or Epic, checksum-verified. If a full Steam
   download is already there, PortHub checks it against the last file list instead of asking Steam again.
   A copy is judged by its files, not by its store: when a GOG or Epic copy has the same game code as the version a
   port was tested with, it counts as tested. PortHub says so when the version is another one, and asks before it
   goes on with files missing. It finds the game when a store puts it a folder deeper.
2. **Install the port** from its release.
3. **Put the files where the port looks**: its folder, a ZIP it imports, or a folder you pick.
4. **Launch.**

Each step also works on its own, and **Free up space** deletes the download once the game is set up.

## Setup labels

Each installer shows how much PortHub handles (worked out from the recipe in `ports/SetupLevel.kt`, never written
by hand; `SetupLevelTest` checks the rules):

| Label | Meaning |
| --- | --- |
| **1-Click Setup** | PortHub does everything and the port finds the game by itself. At most a pop-up, like a permission. |
| **Semi-auto** | PortHub does the download and install, but you still do a step in the port (pick a folder, tap the game, sign in). A small card floats over the port with the steps (needs "Display over other apps"). |
| **Manual Install** | Files go in by hand, or need a computer first. |

1-Click installers come first on a game's page; the rest go under "Alternative installers" (`primary` in a recipe
overrides that). When there's a choice, we prefer the port's own release, then a small change from its developer,
then prep on the device, then a fork. Fork builds run once ahead of time on GitHub, inside the free allowance,
never per player.

## Making your port work with PortHub

For port developers and anyone writing a recipe. You don't need a fork to be 1-Click, just these.

### The basics

Without these, PortHub can't set the port up at all.

1. **An APK on GitHub Releases** (or a direct HTTPS link), arm64-v8a. Keep the asset name the same apart from the
   version (`myport-1.4-arm64-v8a.apk`) so PortHub can match it.
2. **Same package name and signing key every release**, with a higher `versionCode`, so updates install over the
   old version and keep saves.
3. **Works with the store files as they are.** PortHub gets what Steam, GOG or Epic installs (Windows by default,
   Linux depots or a beta branch if the recipe asks). It can copy some of the files, zip them or extract an ISO, but
   it can't compile anything or run PC tools.
4. **No game files in the port.** Players always bring their own copy.

### Getting to 1-Click

1. **Find the game by yourself.** On start, look in `Internal storage/PortHub/<Game>` (for example
   `PortHub/Hollow Knight`) or a fixed folder your README names, check for a file that's always there, and just
   load it. This is the big one.
2. **Ask for All files access once** (`MANAGE_EXTERNAL_STORAGE`, Android 11+) if you can't read the folder. A folder
   picker (`ACTION_OPEN_DOCUMENT_TREE`) is fine as a fallback, but not as the only way in.
3. **Ignore case in file names.** The files come from Windows, so `Data/Sounds.bank` might be `data/sounds.bank`,
   and Android storage cares about the difference.
4. **Go straight into the game.** No import screen or wizard, first launch or later. A permission prompt or a
   one-time notice is fine.
5. **Support controllers**, and hide touch controls while one is in use. A lot of players are on handhelds.

### Other ways to get there

- **Take the game's path in the intent.** Runners can add an exported activity that reads the `porthub_game_path`
  string extra and opens that game. PortHub prepares the files and starts it (`launch` in the recipe). There's also
  an optional `porthub_touch` extra for on-screen buttons; see the LÖVE and RotatingartLauncher forks.
- **Game inside the APK.** If your port imports the game from its own assets (like CelesteAndroid's personal APK),
  PortHub can add the files under `assets/<folder>` and sign it on the device (`embed`). It's signed with a key on
  the player's phone, so it replaces your release rather than updating it. Mention that so people back up saves.
- **Unity Mono games** may run on our Unity runner without a port at all. That's on us, not you.

### Saves

PortHub can sync Steam and GOG cloud saves with the port's save folder when the player asks, but only if the port keeps saves in shared storage
in the PC layout (say `Internal storage/PortHub/<Game>/Saves`). Saves in the app's private folder can't be reached.

### What PortHub can't do

- Compile a port with the player's game files, on the device or on a server. Ports that need that are Manual.
- Sign in to a store for a launcher. Launchers that download the game themselves (`data.mode: "none"`) work, but
  you sign in inside them.
- Decrypt without your own keys. The only keys used are the Switch `prod.keys` you import, for the optional
  .nsp/.xci conversion.

### Your README

Say what the port needs: store and build (Windows, Linux, beta branch), version, files, region for console games,
and the folder you read. Add a `LICENSE` and a `.github/FUNDING.yml`, and PortHub shows your credit and donation
links on the port's page.

### Adding a recipe

Open an issue or PR with a `recipes.json` entry (fields in [Recipes](#recipes)). A 1-Click port that reads a
fixed folder looks like this:

```json
{
  "id": "mygame-myport",
  "name": "My Game (MyPort)",
  "game": "My Game",
  "steamAppIds": [123450],
  "steam": { "os": "windows", "branches": ["public"] },
  "apk": {
    "repo": "you/myport",
    "tag": "latest",
    "assetPattern": "^myport-.*-arm64-v8a\\.apk$",
    "packageName": "com.you.myport"
  },
  "data": {
    "mode": "shared",
    "target": "PortHub/My Game",
    "include": ["**"],
    "requiredFiles": ["MyGame.exe", "data.pak"]
  },
  "saves": { "cloud": "%WinAppDataLocalLow%Studio/My Game/", "target": "PortHub/My Game/Saves" },
  "notes": "What players should know: which build, what's untested, arm64, Android version."
}
```

Before you open it:

- `GITHUB_TOKEN=$(gh auth token) python3 tools/check_recipes.py` finds the APK;
- `./gradlew testDebugUnitTest` passes;
- **Set up** on a real device installs the port, places the files, starts the game and shows the label you expect.
  Keep it `experimental` until someone has played it from a fresh install.

## What we built or changed for 1-Click

Everything below is ours: ports we built, forks we changed, and tricks inside PortHub that turn a fiddly setup
into one tap.

### Built by PortHub on your device

| Game | What we did |
| --- | --- |
| Enter the Gungeon | Unity runner: the Linux build on Unity's Android player, with our own sound player standing in for Wwise. |
| Stacklands | Unity runner: the Windows build, with Direct3D shaders converted to OpenGL ES and gamepad support added. |
| Bomb Rush Cyberfunk | Unity runner: the Windows build, with its asset bundles converted on the device. |
| Darkwood | Unity runner: the Linux build, with its 4 GB of textures and sound kept in shared storage and gamepad mode fixed. Needs a controller. |
| Ori and the Blind Forest: DE | Unity runner: Unity 5.3, with our own controller support. |
| Risk of Rain 2 | Unity runner: the Windows build with sound, tuned to fix garbage-collection stutter. |
| Slime Rancher | Unity runner: the Windows build, with its Direct3D shaders converted to OpenGL ES and controllers recognized as on Android. |
| MONOMOON, Buckshot Roulette, Vital Shell, Overlooting, Digseum, Nodebuster, Funi Raccoon Game, Outhold, Ballionaire, Arctic Eggs, Magic Archery, A Game About Feeding A Black Hole | Godot runner: the game's own pack on Godot's Android player, with touch as the mouse, stand-ins for desktop add-ons, and C# games on Microsoft's .NET for Android. |
| Celeste | Embed build: your Steam files go inside CelesteAndroid's APK, which imports them on first launch. |

### PortHub forks

When a port only has a folder picker, we use a fork under [PepePondo](https://github.com/PepePondo) that reads
PortHub's folder by itself (asking once for All files access):

| Game | Fork | What we changed besides that |
| --- | --- | --- |
| Fallout, Fallout 2 | [fallout1-ce](https://github.com/PepePondo/fallout1-ce), [fallout2-ce](https://github.com/PepePondo/fallout2-ce) | |
| Torchlight | [torchlight-rekindled](https://github.com/PepePondo/torchlight-rekindled) | |
| System Shock EE | [system-shock-android](https://github.com/PepePondo/system-shock-android) | |
| FTL | [pocket-wormhole](https://github.com/PepePondo/pocket-wormhole) | |
| Red Alert 2 | [ra2-engine](https://github.com/PepePondo/ra2-engine) | |
| Alabaster Dawn, CrossCode | [alabaster-android](https://github.com/PepePondo/alabaster-android) | |
| Jedi Knight: Dark Forces II | [OpenJKDF2](https://github.com/PepePondo/OpenJKDF2) | |
| SimGolf (GOG) | [opensgolf](https://github.com/PepePondo/opensgolf) | |
| Plants vs. Zombies | [PvZ-Portable](https://github.com/PepePondo/PvZ-Portable) | |
| Kingdoms of Amalur | [open-amalur-android](https://github.com/PepePondo/open-amalur-android) | Plays the game in place, and takes the engine from the official Open Amalur release on first start, so the fork never ships it. |
| Slay the Spire 2 | [Sts2MobileLauncher](https://github.com/PepePondo/Sts2MobileLauncher) | Imports the files PortHub copied and starts straight into the game. Includes an optional mod, off at first, that keeps the Early Access notice inside its panel (`tools/sts2-disclaimer-fit`). |
| Axiom Verge, Cobalt Core, Celeste (alternative), Terraria with tModLoader | [RotatingartLauncher](https://github.com/PepePondo/RotatingartLauncher) | Takes the game from PortHub's ZIP and starts it straight away, skipping the launcher's own screens. Runs FNA games on Mono with a stand-in Steam API and a controller touch layout. Cobalt Core gets FMOD fetched on first launch, plus our own stand-ins for the parts it needs. Celeste doesn't start on some devices. |
| Fields of Mistria | [fields-of-mistria-android](https://github.com/PepePondo/fields-of-mistria-android) | Keeps saves where PortHub can reach them, so Steam saves can be downloaded. |
| Undertale, DELTARUNE, VA-11 HALL-A, Boneraiser Minions, 12 is Better Than 6, Risk of Rain, DEADBOLT | [Butterscotch](https://github.com/PepePondo/Butterscotch) | A GameMaker runner. Adds functions these games need, touch controls per game, and a controller that can act as keyboard and mouse. |
| Gravity Circuit | [love-android](https://github.com/PepePondo/love-android) | A LÖVE runner that opens the `.love` PortHub pulls out of the Windows `.exe`, with touch controls that hide when a controller is used. |

How the forks work:

- Changes live on a `porthub` branch (the default). Each fork installs next to the original app under its own
  package name and publishes a signed release that the recipe installs.
- The `PortHub` workflow is **manual only** (Actions > Run workflow). It merges upstream (opening an issue on a
  conflict) and builds a release.
- All forks share one signing key (`PORTHUB_KEYSTORE_BASE64` / `PORTHUB_KEYSTORE_PASSWORD`). Keep the backup safe:
  builds signed with another key can't update existing installs.
- StS2 Mobile can't be built without the game, so its fork repackages the upstream APK (`porthub/build.sh`). Re-run
  it after each upstream release.
- `credits.json` marks forks with `forkOf`, so their pages credit the original developer.

Can't be forked this way: ports whose build compiles the game's own executable (the Prince of Persia trilogy) and
ports that only read through a folder picker (Julius, Resident Evil 1996). CelesteAndroid gets around it with an
embed build.

### Tweaks inside PortHub

- **Xbox discs:** extracts your ISO straight into the folder the port reads (14 ports, including Most Wanted,
  Carbon, Underground 2, Black, Def Jam and DW5).
- **N64 ROMs:** converts any byte order to the big-endian `.z64` the ports expect.
- **Switch dumps:** converts `.nsp`/`.xci` to the exefs/romfs folders some recompilations want, with your own keys.
- **ZIPs and re-rooting:** packs the game into the single ZIP a port imports, or moves the files up to the folder a
  port expects (OpenXcom).
- **Home apps:** runner-based games (Gravity Circuit, Axiom Verge, Cobalt Core) get their own app icon, since some
  handheld launchers ignore pinned shortcuts.
- **Steam and GOG cloud saves:** copied into the port's save folder when you press Sync now, where the port keeps saves in shared
  storage (see [Recipes](#recipes)). PortHub asks if both copies changed, and backs up what it replaces.
- **Smarter downloads:** an existing Steam download is checked locally instead of fetched again.

## Console ports from your own backups

Console ports are in, but they're not what we're working on right now. The focus is games you can set up straight
from your Steam, GOG or Epic library, since dumping your own discs or cartridges is a lot more hassle. New console
recipes and fixes still land, just less often.

The **Consoles** tab lists every console game with an Android port: 20 hand-written recipes (N64 decomps and
recompilations, four Switch recompilations), every console port in the catalog, and about 440 more from
`assets/extra_ports.json` that the catalog doesn't list yet. [docs/console-ports.md](docs/console-ports.md) lists
the 345 whose README needs are recorded, by system and by what they want (regenerate with `tools/console_list.py`).

- **What each port wants** (from its README) is in `assets/console_inputs.json`: `file`, `folder`, `either`,
  `manual` (a fixed folder of its own), `pc` (prepared on a computer), `none` or `gone`. Step 1 on the game's page
  follows it, with the README's version, region and key requirements.
- **Xbox / Xbox 360 discs**: ports marked `iso` get **Extract from ISO** (`backup/Xiso.kt`, plain XDVDFS, no
  decryption). Ports with `extractTo` read a fixed folder (Most Wanted, Carbon, Underground 2, Black, Def Jam, DW5,
  …), so **Set up** asks for your ISO, extracts it there, installs the port and opens it: 1-Click.
- **Switch .nsp/.xci → exefs/romfs** (optional): import the `prod.keys` from your own Switch (Settings, System files and keys), and ports
  that only take extracted folders offer **Convert .nsp/.xci** (bundled hactool, `backup/SwitchConvert.kt`; built by
  `tools/build-hactool.sh`). Not supported: compressed NCAs, .nsz/.xcz.
- **Identifying backups**: N64 ROMs by header id and SHA-1 (imported as big-endian `.z64`); Switch dumps by title id
  (used in place, never copied); other ROMs by file name. Add whole backup folders under Add games.

PortHub never downloads console games, ROMs or keys. You bring dumps of games you own.

## Recipes

`app/src/main/assets/recipes.json` has 159 hand-written recipes (139 store games, 20 console). Games with a catalog
match but no recipe get a generic one: install the listed APK and copy the game to `Internal storage/PortHub/<game>`.
Steam games match recipes by app id, GOG and Epic by title (`game`, `aliases`). Store games never get a port made
from a console release only; their page points to the Consoles tab.

| Field | Use |
| --- | --- |
| `apk.repo`, `apk.tag`, `apk.assetPattern`, `apk.packageName` | The release asset to install. `tag`: `latest`, `newest` (pre-releases too) or a fixed tag. `apk.directUrl` for non-GitHub APKs, `apk.extraAssets` for files needed next to the game (e.g. a patch). |
| `steam.os`, `steam.osArch`, `steam.branches`, `steam.depots` | Which depots to download (first existing branch wins); `depots` names exact depot ids. |
| `data.mode` | `shared` (copy to `Internal storage/<target>`, which the port searches), `stage` (copy there, pick it in the port), `saf` (you pick the port's folder), `source` (console dump used in place), `unity` (Unity runner), `none` (the launcher downloads the game itself). |
| `launch` | `activity`, `gamePath`, `touch`: start a runner with the game's path in the `porthub_game_path` extra, and on-screen buttons in `porthub_touch`. |
| `embed` | `assetsDir`, `exclude`: add the game to the port's APK under `assets/<assetsDir>` and sign it on the device. 1-Click. |
| `unity` | Unity runner settings: the Unity Android player to download, the game's data folder, the APK's package name, patches. 1-Click. |
| `data.include`, `data.requiredFiles` | Globs to copy; files whose absence warns (e.g. the wrong branch). |
| `tested` | The game code the port was tested with: `{ "Game_Data/Managed/Assembly-CSharp.dll": ["sha1:..."] }`. Another store's copy with the same code keeps the Verified badge. |
| `unity.il2cpp.needsSteam` | Only for games that can't run without Steam, or whose online features we keep. PortHub asks Steam whether the player's account has it, and the game gets that answer. Others run without asking. |
| `data.rootMarker`, `data.zipAs` | Re-root at the folder holding a marker file; pack the files into one ZIP the port imports. |
| `portSteps` | Steps left inside the port, with its own button names. Any steps make the recipe Semi-auto. |
| `primary` | `true` leads the game page even if Semi-auto, `false` folds a 1-Click installer away. |
| `experimental`, `unavailable` | A warning badge; or why it can't be set up (shown instead of the steps, with a link). |
| `androidApp` | The game's official Android version, by its Google Play package name. Open the page first: same game, same maker. |
| `storeLinks` | Shop pages that can't be worked out: `[{ "store": "itch", "url": "https://..." }]`, with `gog`, `itch`, `amazon`, `google_play` or `site`. Only the game's own page, opened and checked. Steam comes from `steamAppIds`; GOG and itch.io pages from `store_links.json`, which `python tools/store_links.py` checks and rewrites. Run it after adding a game. |
| `backup` | Console ports: `system`, `n64Ids`, `sha1`, `titleIds`, `fileName`. |
| `saves.upload` | Sync may also send the device's saves to Steam. Off by default. On for Enter the Gungeon, where a save sent from Android was loaded on a PC, and for Megabonk and Hades (Hades has no `saves`: it hands its files over itself), where the uploaded files reached a PC intact. |
| `saves.gog`, `saves.gogUpload` | The same as `cloud` and `upload` for the GOG copy. GOG's folders are written the way Steam writes them (`GogCloudSaves.kt`), so `gog` is only needed when `cloud` has no root token. GOG uploads are off by default. On for Darkwood, whose files were sent and fetched back intact. |
| `saves.cloud`, `saves.target` | Steam Cloud files under `cloud` (with its root token, e.g. `%GameInstall%Save/`) go to `Internal storage/<target>`, the port's save folder. Without it, cloud saves are mirrored to `Internal storage/PortHub/<game>/Steam Cloud/<token>/...`. |

**Steam Cloud saves** (`saves/SaveSync.kt`, `SteamCloudSaves.kt`). Sync only runs when the player presses Sync now. A mapping is only possible when the port keeps saves
in shared storage in the PC layout; ports that save in their own app folder can't be reached. Debug builds log a
game's real cloud paths: `adb shell am start -n dev.porthub/.MainActivity --es porthub_cloud_list "<app ids>"`.
Checked 2026-12-06 against every Steam recipe:

| Game | Cloud files | Port's saves | Status |
| --- | --- | --- | --- |
| Selaco (GZSelaco) | `%GameInstall%Save/` | `Selaco/savegames` | Mapped |
| Enter the Gungeon (Unity runner) | `%WinAppDataLocalLow%Dodge Roll/Enter the Gungeon/` | `PortHub/Enter the Gungeon/Saves` | Mapped |
| Stacklands (Unity runner, APK built on a PC) | `%WinAppDataLocalLow%sokpop/Stacklands/` | `PortHub/Stacklands/Saves` | Mapped (tested) |
| Oblivion (Oblivion_Android) | `%WinMyDocuments%My Games/Oblivion/Saves/` | `<game>/port/save/Documents/My Games/Oblivion/Saves` | Mapped |
| Skyrim (Skyrim_Android) | `%WinMyDocuments%My Games/Skyrim/Saves/` | `<game>/port/save/Documents/My Games/Skyrim/Saves` | Mapped |
| RimWorld, Valheim (RimDroid, ValDroid) | | | The launchers sync Steam Cloud themselves |
| Hollow Knight (Dual Souls) | `%WinAppDataLocalLow%Team Cherry/Hollow Knight/` | app folder | Mirror only |
| Alabaster Dawn | `%WinAppDataLocal%Default/`, `Backups/` | a folder you pick | Mirror; pick `Steam Cloud/WinAppDataLocal` as the saves folder |
| Slay the Spire 2, Axiom Verge, Plants vs. Zombies, FTL | no root token, or a format the port doesn't read | app folder | Mirror only; their PortHub forks would need a save folder in shared storage |
| Fallout: New Vegas, Oxygen Not Included, R.E.P.O., Skyrim (androidborn) | PC layout | app folder | Mirror only |
| The other Steam recipes | none (no Steam Cloud, or only settings) | | Nothing to map |

**Credits**: each port page shows its developer, source and donation links from `assets/credits.json` (from
`FUNDING.yml` and READMEs; refresh with `python3 tools/update_credits.py` and review the diff).

**Recipe check**: `GITHUB_TOKEN=$(gh auth token) python3 tools/check_recipes.py` checks that every recipe's release
asset still exists. The `Recipe check` workflow is disabled and has no schedule.

## Build and release

Needs the Android SDK (platform 36) and JDK 17+ (Android Studio's JBR works). Tests: `./gradlew testDebugUnitTest`.
The `Build and test` workflow does both from a clean checkout. It runs on every pull request, or by hand for a branch without one (`gh workflow run build.yml --ref <branch>`), and keeps no app.

```
./gradlew assembleDebug                                  # debug build, arm64 + x86_64 (emulator)
./gradlew assembleRelease -Pporthub.deviceOnly=true      # arm64 release APK
```

Releases are signed with the same key as earlier builds so they install over them; keep using that key.
Before publishing, run `python3 tools/check_release.py <apk>`: it checks the key, version and contents.

PortHub updates itself (`AppUpdater.kt`): on start it checks this repo's latest full release (at most every 6 hours,
switchable in Settings) and offers to install it. For each release, raise `versionCode` and `versionName` in
`app/build.gradle.kts`, tag it `v<versionName>` and attach the APK with `arm64` in its name
(`PortHub-<version>-arm64.apk`). Drafts and pre-releases aren't offered.
Release builds also need `-Pporthub.hadesAssets=<folder>` (see `tools/hades-runner`), or Hades I is left out of the APK,
and `-Pporthub.reportsUrl=https://reports.needsome.space`, or PortHub can't send reports.

| Path | What it does |
| --- | --- |
| `steam/`, `gog/`, `epic/` | Store sign-in, owned games, downloads |
| `ports/` | Catalog, recipes, offers, setup labels, credits, APK installer, file placement |
| `backup/` | Console backups: identification, ISO extraction, Switch conversion |
| `ui/` | Compose screens (library, game page, accounts) |
| `providers/` | How each kind of port is set up (`PortProvider`): its steps, and the work between the download and opening the game |
| `Actions.kt`, `StepOverlay.kt`, `CrashReports.kt`, `AppUpdater.kt` | Setup flow, floating step card, crash reports, PortHub updates |

## Reports we collect

PortHub has no analytics or tracking, and it never sends a report by itself. It does collect reports that players send us, so we can fix ports and tell others how a game runs.

When you add your own copy of a game, PortHub compares it with the store's own list of files. For that it asks GOG for the game's public list, and Steam or Epic if you're signed in there and own the game. Your files and their checksums stay on your device.

Since version 0.5.1 you can send a report straight from PortHub: on a game's page, open the ⋮ menu, choose **Report a problem** or **Say how it runs**, then **Send it to PortHub**. You can also share the report yourself or open a GitHub issue with it. This is how sending works:

<img src="docs/screenshots/send.webp" alt="The page before sending, which says what happens with the report and asks what it's about" width="640">

- **You decide each time.** PortHub shows the exact contents, and nothing leaves your device until you press **Send**. With no connection, a report you sent waits and goes out later.
- **What's in it:** the port and its version, PortHub's version, your device model, chips, graphics driver and Android version, the engine the game runs on, and a random number for that report. For a problem, also the error and
  the first lines of a crash. For "how it runs", also your answers. And anything you write yourself.
- **What isn't:** your store accounts, games list, saves, files, or logs. Account names, addresses and names of your own files are taken out of the text, but don't write anything private in it.
- **Where it goes:** our report server, which runs at Cloudflare. Cloudflare sees your network address, as with every website. We keep only a scrambled form of it, for a day, to stop floods of reports.
- **Who sees it:** problems become issues in a private GitHub repository that only maintainers can read. "How it runs" answers that we accept are shown to other players, without your note or the random number.
- **How long:** 30 days, then only counts stay. Before that you can delete a report yourself: **Settings > About & diagnostics**, open it, **Delete it from the server**. It's then also taken out of the issue it became, but GitHub keeps the issue's earlier versions, which only maintainers can see.

How the server works is in [docs/report-gateway.md](docs/report-gateway.md), and its code is in [tools/gateway](tools/gateway).

## Reporting bugs

Good reports get fixed faster, and they're still useful months later when someone hits the same thing. Open an
[issue](https://github.com/PepePondo/PortHub/issues) and keep it to **one bug per issue**, so it can be closed when
that bug is fixed.

### Is it a PortHub bug?

| What went wrong | Where to report |
| --- | --- |
| Sign-in, the library, downloads, Set up, files in the wrong place, the PortHub app itself | Here |
| A game on a PortHub fork, the Unity runner or an embed build (see [What we built](#what-we-built-or-changed-for-1-click)) | Here |
| A community port crashes or misbehaves after it starts | The port's developer (linked on its page in PortHub). If you think PortHub put the files in the wrong place, report it here too. |

### Before you post

- Update to the latest [release](https://github.com/PepePondo/PortHub/releases) and try again.
- Search the issues for the game's name. If someone already reported it, add your details there instead of opening
  a new one.

### What to include

- **Title:** the game, what went wrong, and when. For example: "Stacklands: black screen after the logo (Unity
  runner)" or "Hollow Knight: Set up stops at step 3".
- **PortHub version:** at the top of any crash report, or in Android Settings > Apps > PortHub.
- **Device:** model, chipset (Snapdragon 865, Dimensity 9300...) and Android version.
- **Game:** store (Steam, GOG or Epic), and the beta branch if you picked one.
- **Installer:** its name and label as the game page shows them, e.g. "Celeste (CelesteAndroid), 1-Click Setup".
- **Where it broke:** downloading, installing the port, placing the files, launching, or in the game. Copy any
  message PortHub showed word for word.
- **Steps:** what you tapped from the start, and whether it happens every time.
- **What changed:** if it used to work, which PortHub version, game update or Android update it broke after.
- **Logs:**
  - A game: open its page, the menu at the top right, then **Report a problem**. PortHub gathers the device, the port and the
    last logs, shows you all of it, and lets you leave parts out. Then share, copy or save it, or open a GitHub issue with
    it. PortHub sends nothing by itself.
  - PortHub crashes: PortHub shows a crash report the next time it opens, with the same choices. It also stays in
    Settings > About & diagnostics.
  - Unity runner games write `Internal storage/PortHub/<game>/last-run.log` every time they run, and keep the one before as `previous-run.log`. Attach the one from the run that went wrong.
  - With a computer: reproduce the bug, then run `adb logcat -d > log.txt` and attach the file.
- **Screenshots or a short video** for anything visual (black screens, broken graphics, wrong controls).

Never post passwords, Steam Guard or 2FA codes, or sign-in tokens. PortHub takes account names, addresses and names
of your own files out of its reports, but read a report before you post it. Check logs from other apps for account names before you attach them.

### Template

````
**Game / store / installer:** Stacklands / Steam / Stacklands (PortHub Unity runner), 1-Click Setup
**PortHub version:** 0.3.7
**Device:** Retroid Pocket 5, Snapdragon 865, Android 13
**Where it broke:** launching (after the Unity logo)
**Message:** (copy it exactly)
**Steps:** 1. Set up  2. Launch  3. ...
**Every time?** yes
**Worked before?** yes, on 0.3.5
**Logs:** (crash report in a code block, last-run.log attached)
````

## Notes

- Tested on a Retroid Pocket 5 (Steam, GOG). Epic is untested; many recipes are marked experimental.
- Sign-ins keep only the stores' tokens, encrypted with an Android Keystore key; passwords go to the stores' own
  pages (Steam's QR sign-in never sees yours). Signing out deletes the tokens and cookies.
- APKs download over HTTPS only; plain HTTP is allowed only for Steam's encrypted, checksummed depot chunks.
- Downloads run in a foreground service and stop cleanly at Android 15's daily limit; crash reports stay until you
  dismiss them.
- Android needs about 1 GB free to install apps; PortHub checks free space before copying.
- Not supported yet: encrypted Epic chunks, GOG pre-Galaxy builds.
- Needs "Install unknown apps" and "All files access"; the app links to both.
- Catalog data © OpenPortsGames contributors, CC BY 4.0. Console covers from libretro-thumbnails and the Nintendo
  eShop CDN (`cover`, `assets/console_covers.json`).

## License

PortHub is licensed under the [GNU General Public License v3.0](LICENSE). If you share a modified version, share
its source under the same licence. The libraries PortHub bundles keep their own licences; see
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Ports that PortHub installs, including PortHub forks, are separate
apps under their own licences.
