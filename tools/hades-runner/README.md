# Hades I on Android

This experimental runner uses the Steam Windows Vulkan build. Box64 runs the x64 code. Android handles the window, Vulkan, audio and input without a desktop container. PortHub 0.3.12 includes the experimental Steam recipe. Local builds need the generated runner assets.

## Device checks

On a Retroid Pocket 5 running Android 13, injected gamepad events navigated the menu, selected a slot, moved Zagreus, opened the first door and entered combat. Casting consumed a charge, enemies took and dealt damage, and death returned the player to the House of Hades. The test save reloaded after a process restart. Home and resume restored the picture, controls and audio using a persistent Android surface. The fallback for Android 11 lacks that surface.

The stereo master meter registered nonzero output with Android FMOD and AAudio. Verify dialogue, music transitions and latency by ear. The bridge keeps Android mixer defaults and supports up to eight distinct guest event callback addresses. Unsupported imports can still log a warning and return zero. Physical controls, longer sessions and other GPUs need testing. An earlier build crashed once in VulkanMemoryAllocator at EngineWin64sv.dll +0x33a6fc. Repeated restarts succeeded, but the cause remains unknown.

The game uses its bundled x64 Bink library for character animations as well as movies. The staging helper's `--no-video` option is for diagnostics only. It can leave characters invisible.

## File selection

Steam app 1145360 splits [content](https://steamdb.info/depot/1145361/) and [release binaries](https://steamdb.info/depot/1145363/). Only Hades.exe, EngineWin64sv.dll and bink2w64.dll are needed from x64Vk. The importer places them beside Content. The 720p packages and movies, Vulkan shaders, audio, scripts and binaries total 2,960 files (4,256,141,668 bytes) on the tested installation. The display can still be 1920 by 1080. No game assets belong in Git.

Run the app unit tests with PORTHUB_HADES_DIR pointing to a Steam install for a read-only selection check. Set PORTHUB_HADES_IMPORT_TEST=1 as well to hash and import the files to temporary storage (about 4 GiB). Synthetic tests run without the game.

## FPS setting

The runner adds an Fps button to Options > Display. It limits frames in `present()` and keeps the choice in `porthub_fps.txt`. A limit at or above the screen's refresh rate does nothing, because every frame already waits for the screen. The button is x64 code placed in unused space in the engine. If the engine isn't the known build (38290), neither it nor the game's files are changed.

The code's source is `fps_menu.S`. After changing it, make `fps_menu_blob.h` again, or add `--check` to compare the two:

```sh
python fps_menu.py "$NDK/toolchains/llvm/prebuilt/<host>/bin"
```

Two offsets in `probe.c` (`FPS_UPDATE_OFF` and `FPS_STATE_OFF`) must match the source.

## Native bridge

Build with an Android NDK toolchain from this directory.

```sh
cmake -S . -B build/android -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26
cmake --build build/android
```

The static library expects the existing Box64 bx_import_bridge implementation at final link. The host must call hades_set_window on window creation and clear it before releasing the window. After Box64 initialization, consult hades_wsi_proc from the guest Vulkan loader for global and enabled instance commands. The adapter maps the extension name in both directions and creates a real Android surface. [Android WSI](https://docs.vulkan.org/spec/latest/chapters/VK_KHR_surface/wsi.html) guarantees queue family presentation support. Surface creation takes a temporary window reference to cover concurrent teardown.

The engine indexes tables of three with the swapchain image number. Drivers that make more images (Samsung Xclipse, and the AYN Thor's Adreno 740) used to crash it after three frames. The runner then gives the engine three images of its own and copies each to the screen. The engine reads the BC3 packages when the driver can't read BC7, so PortHub downloads Packages/BC3 in place of Packages/720p for those. To imitate such a driver, set these before starting the game, and stage with `--bc3`. Clear them afterwards.

```sh
adb shell setprop debug.porthub.hades.images 5
adb shell setprop debug.porthub.hades.bc7 0
```

The adapter uses driver allocation and rejects unsupported instance and surface extension chains. Keep guest callbacks out of native driver calls. Unsupported commands return NULL from the lookup. The Hades dispatch table handles the tested renderer path and reports the first unsupported driver command. It maps the desktop BGRA backbuffer, image views and render passes to the Android RGBA surface.

Run the host WSI mock tests with Vulkan headers. No GPU or Vulkan runtime is required (the swapchain copy path itself is exercised on a device).

```sh
cmake -S . -B build/host -DVULKAN_HEADERS=/path/to/include
cmake --build build/host
ctest --test-dir build/host --output-on-failure
```

## Reproduce the Android test

Build Box64 v0.4.4 first with the Android flags from [the IL2CPP runner](../unity-runner/il2cpp/build.sh). Set BOX64 to its source tree with the completed build-a64 subdirectory and ADRENOTOOLS to a libadrenotools checkout (the same one used for the macOS runner). The probe links its objects with PortHub’s PE loader, Windows shims and the macOS runner’s SDL controller support. It needs a JDK, Python 3, CMake, Ninja, Android SDK 36 and an arm64 Android 11 or later device. The packaging helper defaults to NDK 28.2.13676358 and build tools 36.0.0.

Run these commands from tools/hades-runner. Use a separate build directory from the standalone WSI build.

```sh
cmake -S . -B build/probe -G Ninja -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-30 -DCMAKE_BUILD_TYPE=RelWithDebInfo -DBOX64="$BOX64" -DADRENOTOOLS="$ADRENOTOOLS"
cmake --build build/probe
adb -s "$SERIAL" push build/probe/hades-probe /data/local/tmp/hades-import-test
adb -s "$SERIAL" shell 'chmod 700 /data/local/tmp/hades-import-test && /data/local/tmp/hades-import-test --test-imports'
adb -s "$SERIAL" shell rm /data/local/tmp/hades-import-test
python package_probe.py build/probe
adb -s "$SERIAL" install -r build/probe/hades-probe.apk
python stage_probe.py "$SERIAL" "$HADES_DIR" build/probe
adb -s "$SERIAL" shell am start -n dev.porthub.hadesprobe/.GameActivity
adb -s "$SERIAL" shell run-as dev.porthub.hadesprobe tail -100 files/probe.log
```

HADES_DIR must contain x64Vk and Content. Staging transfers one folder at a time via temporary tar archives. For audio, append `--fmod DIR` to the staging command with the two arm64 libraries listed in recipe.json. The script checks both hashes. The standalone probe defaults to silent operation. Uninstalling the app removes **all its local test saves**.

## Display options and movies

The runner adds an FPS button below VSync in the game's Display settings (AUTO, 30, 60, 90, 120 or 144). The choice persists in `porthub_fps.txt` beside the game and the runner limits presentation to that frame rate. Steam ships the 720p packages and movies; the GVulkan engine still looks up some files under `Content/Movies`. Only when that original lookup fails, the runner retries the same file under `Content/Movies/720p`, preserving other installs and mods.

## Widescreen scaling

The runner adapts Hades to the device's aspect ratio automatically: wider than 16:9 uses Hor+ (more view on the sides), taller uses Vert+; 16:9 displays keep the game's native scaling. It applies the Hephaistos engine viewport and camera-center patches to the loaded `EngineWin64sv.dll`, its layout rules to `Content/Game/GUI`, `Animations` and `Obstacles` SJSON files, and the Hades-Any-Aspect-Ratio `UIData.lua` screen-size replacement plus HUD placement snippet. `Profile*.sjson` display sizes are updated to the window resolution. Original files are kept under `.porthub-widescreen/orig` and patched from them on each start, so game reinstalls and updates are safe; if files or engine patterns don't match, the runner logs it and leaves the 16:9 UI untouched. Credits: [Hephaistos](https://github.com/nbusseneau/hephaistos) (MIT, Nicolas Busseneau) and [Hades-Any-Aspect-Ratio](https://github.com/TLin-Y/SteamAnyAspectRatioMods) (MIT, TLin-Y); see `WIDESCREEN-LICENSES.txt`.

## Graphics drivers

PortHub can give the runner a Vulkan driver the player imported (Settings → Graphics drivers). `vkload.c` loads Vulkan through AdrenoTools: `PORTHUB_DRIVER_DIR`, `PORTHUB_DRIVER_LIB` and `PORTHUB_DRIVER_HOOKS` select the driver; without them, or after a fallback, it opens Android's `libvulkan.so`. `BridgeProvider` and `Starts` keep the per-game choice and safe mode; `DriverStart.java` sets the environment once per app process before the native library tests or starts Vulkan. If the selected driver can't be opened or doesn't start Vulkan 1.1, the runner writes `PORTHUB_DRIVER_STATUS` and falls back to Android's driver; `DriverSetting` reports that error. PortHub's `HadesSetup.build` adds `assets/porthub.properties` (`drivers=on` plus the host certificate) and `libhook_impl.so`/`libmain_hook.so` to the signed runner APK. Existing Hades installs need Set up again (or Reinstall) after PortHub is updated to receive the new runner.

## Opt-in PortHub build

After the CMake build, generate the bundled assets with `--assets app/src/main/assets`; a normal Gradle build includes them. Only `runner.apk` and `recipe.json` are tracked (no game files).

```sh
cmake --build tools/hades-runner/build/probe
ANDROID_HOME="$ANDROID_HOME" python package_probe.py tools/hades-runner/build/probe \
    --ndk 27.2.12479018 --assets app/src/main/assets
./gradlew :app:assembleRelease -Pporthub.deviceOnly=true
```

Rebuild `runner.apk` and copy `recipe.json` whenever `tools/hades-runner` changes, then commit both under `app/src/main/assets/hades/`. The resulting PortHub build offers Set up for Steam app 1145360 on arm64 Android 12 or later. PortHub downloads the selected files, obtains the pinned Android FMOD libraries, and signs a small runner APK with an inventory of SHA-256 digests. Android may prompt to confirm installation. PortHub grants read access to the Hades download while the runner copies and verifies it. Keep space for both the download and private copy (about 8 GiB total plus overhead). The player never needs to pick a folder or configure Box64. A failed import can retry from PortHub and skips verified files. Saves live in the runner's private Users directory. Uninstalling the runner deletes those saves.

## Reinstalling and updating

**Reinstall** uses the completed download for the current Steam branch. PortHub checks the required files and reuses a private digest list when the paths, lengths and modification times match. The runner verifies files against that signed list before launching. Missing required files or a changed inventory trigger a Steam check. **Update from Steam** explicitly checks the current Steam release and rebuilds the inventory. A Steam update can take longer when Steam is slow to return the depot list.

PortHub shows the active step separately from the progress of the current operation. After Android confirms installation, the runner shows progress by bytes verified and the number of files completed. The two figures can differ because the files vary in size.

## Two-app test and limitations

On a Retroid Pocket 5 with Android 13, a separate trial build used the normal PortHub library and a live Steam account. After Steam sign-in, selecting Hades and tapping **Set up** opened Android's install permission screen. Allowing installs and returning to PortHub started the download automatically. Steam delivered 2,960 game files (4,256,141,668 bytes). PortHub fetched FMOD, built and signed the runner, and displayed Android's **Install** confirmation.

After confirmation, the runner imported the files automatically and opened the game. The host used internal storage because its external files directory was unavailable. All-files access remained off. The player could start a new game, move and attack. **Play** reopened Hades after a cold restart without repeating setup.

After the first door, the pause menu confirmed an autosave in Tartarus. Reinstalling the runner preserved the save. Slot one resumed in the same chamber.

The recipe requires ARM64, Android 12 or newer, 4 KiB pages and Vulkan 1.1. The runner checks instance creation, a graphics queue and swapchain support before import. Rendering still depends on the driver. Other GPUs, Android versions and external storage still need wider testing.

## Saves

On first installation PortHub checks Steam Cloud for Profile1.sav through Profile4.sav. It verifies each download against Steam's byte count and SHA-1 before passing read-only files to the signed runner. It skips automatic import if a local slot already exists. Cloud unavailability does not block play. Setup updates keep local progress. There is no upload or continuous sync.

Quit Hades from its title screen before using the cloud menu on its PortHub page. **Export to PortHub Saves** creates timestamped .sav files in Android Files under **PortHub Saves**. **Import from Steam Cloud** replaces matching slots after confirmation. **Restore a .sav file** uses the Android document picker and the slot number in the filename. Both operations back up replaced profiles to **PortHub Saves** first. A failed backup stops the replacement. Local settings, temporary files and controls stay on the device.

The Files location is a read-only view of snapshots stored by PortHub. It works without all-files access even on the Retroid's adopted storage, where MediaStore could not write to Downloads. Export before uninstalling Hades. Copy snapshots elsewhere before uninstalling PortHub or clearing its data.

The Retroid test loaded a live Steam Cloud profile into the House of Hades. With the game paused in the background, export was blocked. After quitting, manual import and restore each produced a backup matching the prior export by SHA-256. Restoring from the Android picker loaded the same progress. Uninstalling Hades left the snapshots intact.

## Touch controls

The activity hosts PortHub's `TouchOverlay` when `porthub.properties` has `touch=on` (HadesSetup writes it). `input.c` exposes `nativePad`, `nativeTouch` and `nativeSuspend`: the virtual pad is merged with the physical controller and the free finger updates `m0_pad.touch_x/y/down` for the SDL mouse state. While the quick menu is open input is held back and the virtual state zeroed. Rebuild the runner APK with `package_probe.py --assets app/src/main/assets`; existing installs can use Update runner or Set up again to receive the new runner.

## Launcher icon and Back button

The runner APK declares `@drawable/ic_launcher`; when PortHub builds the signed Hades app, `HadesSetup` replaces that placeholder with the Steam Hades icon (`GameIcon.forSteamApp`). Android's Back button and back gesture must not finish the activity or kill the game without saving: `input.c` maps `AKEYCODE_BACK` to gamepad B/cancel and `GameActivity.onBackPressed()` sends the same short tap, while `android:enableOnBackInvokedCallback="false"` keeps legacy key delivery to the native input queue. Rebuild the runner APK and PortHub, then Reinstall/Set up Hades again to update the app.

## Dialogue regression

The runner uses compressed voice samples and the game's volume controls. Some conversations use spatial voice templates without setting a source position. For example, on the first House visit, Hypnos's greeting had a world position but his dialogue started at the map origin, over 5,000 units from a listener with a 1,600-unit audible range. New spatial VO events now start at the listener. The game can still set the source for world chatter.

On the Retroid Pocket 5, compare the nearby greeting with the first conversation with Hypnos. Listen for the complete spoken line over the music. Then check Hades, Zagreus's reply and Nyx. In a diagnostic build the game mix contained all four voices, and spatial greetings retained their world positions. The CLI test checks that only spatial VO gets the default. Check other rooms, audio outputs and longer sessions separately.

## Collision regression

The Steam engine reads the MSVC data export `_FInf` during polygon collision tests. The runner must supply the address of positive single-precision infinity. The CLI test above checks that binding without loading game files.

On the Retroid Pocket 5, hold Up from the House of Hades pool steps after control returns. The brazier should block movement and the player should still be able to walk away. Before the fix this route continued into the corridor behind the wall. In Tartarus, walk into a pillar, then land the third sword strike with a thug between the player and a solid railing. The test run stopped at the pillar and the railing triggered Wall Slam damage. The original sword velocities are unchanged. Compare unobstructed knockback against the desktop game separately.
