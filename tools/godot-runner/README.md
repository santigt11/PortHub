# Godot runner

Runs the PC version of a Godot game on Godot's own Android player, from the player's unchanged game file. Set up downloads the game, puts its
pack in `PortHub/<game>/Game` (on the SD card if the download was there), and builds a small app for it on the device (`GodotBuilder`).

- **`template/`** is that app without a game: Godot's Java side from Maven Central (MIT) and PortHub's helpers. The Java side and the engine have to be
  the same version, and the game has to be made with that version or another patch release of it (4.4.x), so each needs its own template. So far: 4.1.1, 4.2.2, 4.4.1 and 4.6.3.
- **The engine** (`libgodot_android.so`, about 20 MB) isn't in PortHub. The device downloads it from Maven Central and checks its SHA-256 (`GodotSpec.engine`).
- **`override.cfg`**, which PortHub writes next to the pack, is read by Godot over the game's own settings.
  - `_custom_features="s3tc,bptc"` makes it take the PC's textures. Godot unpacks them if the graphics chip can't use them, which costs memory.
  - `steam.gd` is a stand-in for GodotSteam that answers that Steam isn't there, except for games that need it (below). It has the names the games so far use; others will need more.
  - `boot.gd` runs first and puts the stand-in ahead of the game's own autoloads, because some use Steam while they're being made. It also adds the game's first scene
    itself, so that scene is there before the first frame, as it is on a PC. Nodebuster's autoload counts on that and crashed without it.
  - `discord.gd` is a stand-in that shows nothing, for games with the discord-rpc-gd add-on (4.6 on only). Scripts that name the add-on don't load without it.
  - `sentry/` does the same for the Sentry add-on (crash reports to a game's makers): nothing is collected or sent. From 4.6 on only, too.
  - `"loadFirst"` in a recipe names scenes that `mobile.gd` loads one by one before the first scene is ready. Funi Raccoon Game asks for 73 at once, and Godot's loading
    threads then wait for each other's script and shader locks for good: a thread that waits takes on another load while it holds a lock. Settings don't prevent that:
    `max_threads` 1 hangs too, 0 crashes at the start, and a low `low_priority_thread_ratio` only makes it rarer.
  - `mobile.gd` keeps shadows to the few lights nearest to the camera, with fewer on slower graphics chips. It also hides what a game hides with
    `transparency`, which the mobile renderer ignores. Its list may hold things the game has deleted, so nothing goes into a typed array there: Godot crashes on that. And it corrects Godot's entries for Xbox controllers, whose released triggers otherwise read -1, which
    many games take for held down. The Retroid's own controller is one of those. (Found by [monomoon-android-unofficial](https://github.com/clankerlicious/monomoon-android-unofficial); checked in Godot's source for 4.1 and 4.6.)
- **From 4.6 on** Godot takes no pack from outside the app, and no script to run first. There the app holds the few small files Godot starts with (the game's settings, class list and
  uid list, copied on the device), and `mount.gd` opens the pack before the game's own autoloads. The errors about translations and the cursor in the log come before that; `mount.gd` loads them afterwards.
- **Add-ons with native code** that have an Android version of their own go in the recipe's `addons`: the device downloads them from their makers' release (Godot Jolt for Arctic Eggs).
- **`"opengl": true`** in a recipe draws with OpenGL instead of Vulkan, for games that crash the graphics driver there. They look a little different.
- **Games written in C#** (`dotnet` in the recipe, Godot 4.2 only so far): the player's own `data_..._windows_x86_64/*.dll` files run as they are, on Microsoft's .NET runtime
  for Android, which the device downloads (`GodotDotnet`).
  - `startOnUse` clears one flag on the game's classes in the app's copy. That runtime sets classes up earlier than the one on Windows does, and Ballionaire read its own data before it was there.
  - `classes/` is a small library that adds a "Steam" class (it passes everything on to `steam.gd`) and empty Spine classes, because C# looks for them in the engine and not among the
    scripts. Animated Spine figures aren't shown: Spine's own library needs a licence we don't have.
- **Which files Godot may open:** only those below the folders its activity names, so `GameActivity` names the game's folder and `PortHub/<game>/Saves` (`user://`).
- **Touch:** the first finger is the mouse. It points for 80 ms before it presses, because desktop games expect the pointer to be there already. Back is Escape.

## Games that need Steam

Some games close when Steam isn't running. PortHub doesn't change or skip that check. With `"needsSteam": true` in the recipe it answers it with the truth:

1. When the player presses Play, PortHub, which is signed in to the player's own Steam account, asks Steam whether the account may use this game (`SteamManager.confirmedOwned`).
2. It passes the yes or no to the game's app over the bridge (`PortBridge.steam`, `SteamAnswer`). The app takes it only from the PortHub that built it, and only for its own game.
3. With a yes, `steam.gd` says Steam is there, for that game only. With a no, or signed out, the app doesn't start the game and says why.

A yes holds for 30 days without asking again, so the game also starts offline and from the home screen. There's no name, achievement or anything online, and `steam.gd` never makes those up.
Never set this for a game with real copy protection, and never answer yes without having asked Steam.

## Adding a game

1. `python tools/godot_check.py <game folder>` says which Godot version it was made with, and whether it's encrypted or has native add-ons. PortHub never decrypts a pack.
   Native add-ons are Windows or Linux programs: without a stand-in the game can't use them.
2. A new Godot version needs a template: add it to the lists in `template/build.gradle.kts` and `app/build.gradle.kts`, and put the SHA-256 of both files in `jni/arm64-v8a` in the recipe.
3. Look for `restartAppIfNecessary`, or a game that closes itself right after starting: it needs Steam (above).
4. Add a recipe with a `godot` section. `GodotPackTest` checks that its template is there.
