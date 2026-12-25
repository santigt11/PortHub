# The port bridge

A port can answer a few questions from PortHub through a content provider in its own app. It's optional: PortHub treats a
port without one as "unknown" and never blocks Play because of it.

PortHub's side is `ports/PortBridge.kt`. The working example is
`tools/bridge/java/dev/porthub/bridge/BridgeProvider.java`, which the Unity runner and the macOS runner share.

## Protocol 1

Provider authority: `<package>.porthub`, exported. Calls go through `ContentResolver.call`.

| Method | Returns |
|---|---|
| `capabilities` | `protocol` (int, 1), `methods` (string array, for example `["status", "running"]`). List `running` only if the answer comes from Android itself. |
| `status` | `running`: the game is open now. `storage`: it can read Internal storage. `ran`: it has stayed on screen for a minute at least once. |
| `configure` | Optional; list it together with `settings` (string array of names) in `capabilities`. Keeps the numbers given as extras for the game's next start, 0 for any name left out, and returns what it kept. The Unity runner has `height` and `fps`. |
| `safe` | Optional. The next start, if it comes within two minutes, leaves out the kept settings and the driver. Nothing that's kept is changed. Returns `safe`: true. |
| `driver` | Optional, for a port that can load another Vulkan driver. Extras: `id` (SHA-256 of the package), `library`, `names`, `hashes` (SHA-256) and `files` (open `ParcelFileDescriptor`s). The port copies the files into its own storage, checks them, and returns the `driver` it kept. Without an `id` it goes back to Android's driver. |
| `saves` | Optional; list it only if the port can reach its save folder. Every file's path in the folder (`names`), `sizes`, `times` (ms), and `folder`, the SHA-256 of the folder's path, so PortHub knows it means the same one. No `names`: too many files. |
| `exportSaves` | With `saves`. Writes the files called `names` to `files` (open for writing). |
| `importSaves` | With `saves`. Puts `files` (open for reading) in place as `names`, all or none. `hashes`: their SHA-256. `times`: when they were made. `was`: the size and time (`"<size>:<ms>"`) of the file each replaces, `"-"` for none; if one differs, nothing changes. |
| `diagnostics` | Optional. How the last runs went. `runs`: up to 5 lines, newest first, `<start in ms> <process id> <settings it started with>`. `crash`: `<ms> <process id>`, then the last Java crash. From Android 11, Android's own records as arrays, newest first: `exitTimes`, `exitPids`, `exitReasons`, `exitStatuses`, `exitMemory` (KB), `exitNotes`, and `trace`, a read-only file about entry number `traceOf` if it's a native crash or a hang. Before Android 12, `crashLog`: the end of Android's crash log. |
| `touch` | Optional, for a port with PortHub's touch controls (`touch=on` in its properties). Returns `touch`, the settings as JSON. With the extra `touch` it replaces them first; settings that don't pass the checks in `TouchSettings.java` are refused. A running game reads them at its next start. |

`status` can also say how the last start went. `failedAt`: when it began, if it ended before the game got going. `driver`: the
driver the port has, or empty. `driverFailed`: a start with it crashed, so it isn't used until PortHub sends one again.
`driverUsed`: the GPU name the driver gave at the last start, empty if Android's was used. `Starts.java` keeps these notes: a
start counts as good after 20 seconds on screen, once the game has drawn 300 frames (macOS runner), or when the player leaves.

Leave a key out if the port can't tell; PortHub reads that as unknown. Throw for a method you don't have. PortHub gives
the two calls 5 seconds together.

PortHub uses `running` to refuse a setup or rebuild while the game is open, and shows the others on the game page. It
never starts anything because of an answer. The saves panel stays greyed out while `running` is true. A `false` from a port that
doesn't list `running` counts as unknown, because the first version of the Unity runner's bridge always said false; PortHub then
asks the player to confirm that the game is closed.

## Who may call

- PortHub only calls an app signed with the certificate it expects, and only if that app owns the authority.
- The port checks `getCallingPackage()` and that app's certificate against `host` and `hostCert` (SHA-256, lower-case hex)
  in its `assets/porthub.properties`. PortHub writes both when it builds the app.
- Run the provider in its own process (`android:process`), so a question doesn't load the game.
- Don't offer a method that runs commands, returns full file paths or hands out store sign-ins.

## Saves

PortHub names the save folder in the port's properties (`syncSaves=`), from the recipe's `saves`. `SaveStore.java` does the work: names can't
leave the folder, links aren't followed, at most 500 files and 1 GB go at once, and all three methods refuse while the game is open. New saves are
copied and checked first. The old ones are kept in the app's own storage until every new one is in place; if that's cut off, the next
start or call puts them back.

PortHub uses this for a sync, an export, an import and a restored backup (`Actions.freshSaveSync`), with its own backup on top. It works on a copy in
its external cache. Without `saves`, as in apps built earlier, or with too many files, it uses the folder directly, as it did before. Looking at
a save's status always does. A recipe whose save folder is the game's folder too (Risk of Rain 2) doesn't get `syncSaves`.

Hades keeps them private and has its own provider, `<package>.saves`
(`tools/hades-runner/SaveProvider.java`): it accepts only `Profile1.sav` to `Profile4.sav`, gets read-only files to import and
separate write-only files to export to, and refuses while the game is open.

## Diagnostics

`Runs.java` notes each start and keeps the last Java crash. PortHub asks only when the player reports a problem. It matches starts and endings by
process id and time (`GameRuns.kt`). From Android's file about a native crash it reads only the signal, message, thread name and calls (`NativeCrash.kt`), because
the file also holds the game's memory. All of it goes through `ReportCleaner` and is shown before it's shared.

The log itself stays a file in the game's folder: `last-run.log` and `previous-run.log`, or `Logs/game.log` and `Logs/game.prev.log`. If the run before the
last one crashed, the report has that run's log. `tools/symbolize.py` names the source lines in our own libraries, if you still have the build with symbols.

## Testing

adb's shell has no package name there, so it's always refused. Install the app and its test APK
(`gradlew assembleDebug assembleDebugAndroidTest`), then:

    adb shell am instrument -w -e pkg <package> dev.porthub.test/dev.porthub.BridgeCheck

Add `-e touch read|show|standard` to read or set the touch controls (`-e touch check` tests how layouts are read), `-e safe 1` to ask for a safe start, or `-e drivers <zip>,<zip>` to try driver packages (see `BridgeCheck.kt`).
