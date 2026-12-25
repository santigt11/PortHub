# Unity runner prototype

This prototype runs a **desktop build of a Unity Mono game** on Unity's own Android player. It has been tested on a Retroid Pocket 5 with:
- Enter the Gungeon (Steam, Linux build, Unity 2017.4.27f1): the steps below;
- Stacklands (Steam, Windows build, Unity 2022.3.4f1): see [Unity 2022 Windows builds](#unity-2022-windows-builds-stacklands);
- Bomb Rush Cyberfunk (Steam, Windows build, Unity 2021.3.20f1): see [Bomb Rush Cyberfunk](#bomb-rush-cyberfunk-windows-unity-2021).

**Status (2026-12-06):** the game plays: hub, levels, enemies, controller, pause menu and fog-of-war all work.
- **Sound:** works, through PortHub's own player (`akplayer/`, see below) in place of Wwise. Nothing of Audiokinetic's is shipped.
- **Bullets and intro cards:** draw correctly (see the Gungeon patches in step 2).

**Known issues:**
- **The mix is muddier than real Wwise.** Recordings of both on the device have the same loudness, but PortHub's player has about 4 dB more deep bass (31–63 Hz) and about 2 dB less low-mid (250–500 Hz). Quiet sounds such as the teleporter get buried. The high-pass filter now applied to the music did not close the gap. The cause is still open: it could be the filter curves, HDR, or the Vorbis decoder.
- **HDR and the high-pass and low-pass filters are approximations.** The 0–100 filter values are mapped to cutoffs by an estimated curve. HDR follows the bus threshold, ratio and release, but not Wwise's exact window behaviour.
- **Every scratch render texture is cleared when Gungeon's renderer takes it.** This fixes the bullet trails but costs some GPU time each frame. Clearing only the one stale texture would be cheaper, but it hasn't been identified yet.
- **The rolling cube enemies' spin animation looks wrong** (reported 2026-12-06). They use ZeldaChargeBehavior with directional tk2d clips; nothing there is Android-specific, so it needs a screen recording to diagnose. Set aside for now.

## One-click setup in PortHub

PortHub sets Enter the Gungeon up on the device with one tap (recipe `etg-unity`, labelled 1-Click):
1. Downloads the Linux depot from Steam.
2. The first time, asks the player to agree to Unity's terms, then downloads Unity 2017.4.27f1's Android Support (the macOS `.pkg`) from Unity's server. It checks the SHA-256 and keeps only the files the build uses, in PortHub's private storage (`UnityPlayerFiles.kt`).
3. Runs the patcher, built for Android as `libunityprep.so`: `prepare`, `patch`, `settings` and `libunity`, the same steps as below.
4. Copies the bundles and the game's `libAkSoundEngine.so` to `Internal storage/PortHub/<game>/StreamingAssets`.
5. Builds the game's APK from PortHub's template (`template/`): Unity's `classes.jar` is converted with d8, the package name and title are set per game, and the APK is signed with a key kept in the device's keystore (`UnityBuilder.kt`). Then it installs and launches it.

Stacklands (recipe `stacklands-unity`, a Windows build of Unity 2022.3.4f1) adds three steps to this, the device versions of the [Unity 2022 steps](#unity-2022-windows-builds-stacklands):
- **Class libraries:** PortHub streams Unity's Linux Editor (`Unity-2022.3.4f1.tar.xz`, 3 GB) from Unity's server and keeps only `Editor/Data/MonoBleedingEdge/lib/mono/unityjit-linux` (44 MB). The folder sits about 650 MB into the archive, so the download stops after about 700 MB. The files are checked against one SHA-256 over all their hashes (`UnityClassLibs.kt`), and `prepare` gets the folder as its fourth argument.
- **Shaders:** the patcher's `gles3` command is `scripts/unity_gles3.py` in C# (`patcher/Gles3.cs`). It reads and writes Shader objects with `patcher/UnityFile.cs` and the Unity 2022.3 layouts (`patcher/layouts-2022.3.json`, from UnityPy), and runs `libshaderxlat.so` (shaderxlat with HLSLcc, built for Android). On Stacklands it writes the same programs as the Python script.
- **Controller:** `PortHub.AndroidInput.dll`, passed as `PATCH_ANDROID_INPUT`. The `-force-gles30` option reaches the player through `assets/porthub.properties` (`args=`).
- **Touch gamepad:** when the recipe qualifies (`touch=on` in `porthub.properties`), `GameActivity` hosts PortHub's `TouchOverlay` and `VirtualPad` adds an Xbox controller to this app's Android input devices, so Unity and games' Input System or legacy Input read it as a normal controller. The overlay is not added for games with their own touch mod (Stacklands). Unity's own `TouchScreenKeyboard` requests the system keyboard only when a text field needs it.
- **Log file:** the template's GameActivity writes the app's logcat to `Internal storage/PortHub/<folder>/last-run.log` on each start (the run before is `previous-run.log`), so a crash can be read on a phone without adb.
- **Touch buttons:** the recipe's `mods` lists PortHub's own game mods. The build copies each one from `assets/unity/mods/<id>` to the saves folder's `Mods/`, where Stacklands' own mod loader finds it. `mods/stacklands-touch` (`porthub_touch`) adds three buttons under the time bar for the pause menu, pausing time and snapping cards to the grid: things a touchscreen can't otherwise reach. The buttons are copies of the game's fold button and call only the game's public methods, with no Harmony patches.

Bomb Rush Cyberfunk (recipe `bomb-rush-cyberfunk-unity`, Unity 2021.3.20f1) uses the same steps with Unity 2021's player and class libraries, plus:
- **Bundles:** with `gles3Bundles`, the asset bundles copied to `Internal storage/PortHub/Bomb Rush Cyberfunk/StreamingAssets` go through `gles3` in one call, in place. `patcher/BundleFile.cs` reads and writes the LZ4 bundles, and `UnityFile.cs` reads their type trees. Programs that several bundles share are translated once. `.porthub-converted` in that folder records which bundles are done (size and date of the game's copy, plus a converter version), so a rebuild converts only new or changed bundles.
- **Settings:** the edits pick `layouts-2021.3.json` or `layouts-2022.3.json` by the file's Unity version. Both files are made by `scripts/make_layouts.py`.
- **`boot.config`:** `bootConfigRemove` drops the `gfx-enable-gfx-jobs` and `gfx-enable-native-gfx-jobs` lines.

The 2022 player's libraries are copied in unpatched (the recipe's `player.libs`, `patchLibunity: false`), and the settings edit sets `BuildSettings.m_GraphicsAPIs=11`.

Prebuilt pieces PortHub ships, all PortHub's own code:
- `app/src/main/jniLibs/arm64-v8a/libunityprep.so`: built by the manual workflow `.github/workflows/unityprep-android.yml` (NativeAOT, linux-bionic-arm64).
- `app/src/main/jniLibs/arm64-v8a/libshaderxlat.so`: built by the same workflow with the NDK, from `shaderxlat/` and Unity's HLSLcc (MIT, pinned commit).
- `app/src/main/assets/unity/pad/<abi>/libporthub_pad.so`: built by `tools/bridge/pad/build.sh`; lets the touch controls appear as a controller (`tools/bridge/touch`, `VirtualPad.java`).
- `app/src/main/assets/unity/PortHub.AndroidInput.dll`: built by `androidinput/build-dll-stubs.sh` against `androidinput/stubs/` and .NET Framework 4.x reference assemblies.
- `app/src/main/assets/unity/mods/porthub_touch/PortHub.StacklandsTouch.dll`: built by `mods/stacklands-touch/build-dll-stubs.sh` against `mods/stacklands-touch/stubs/` and .NET Framework 4.x reference assemblies. `build-dll.sh` builds it against the game's own files, to check that both builds reference the same members.
- `app/src/main/assets/unity/PortHub.AkPlayer.dll`: built by `akplayer/build-dll-stubs.sh` against `akplayer/stubs/` and .NET Framework 2.0/3.5 reference assemblies, so no game or Unity files are needed.
- The template APK is built with PortHub (Gradle module `:unity-template`). It compiles against a stub `UnityPlayer` (`template/stubs/`).

The game keeps its saves in `Internal storage/PortHub/<game>/Saves`: the patcher's `PATCH_PERSISTENT` points `Application.persistentDataPath` there, and the template's activity moves saves from the app's own folder there on first launch. The game is signed with a key in this device's keystore, so a reinstalled PortHub makes a new key and Android won't update the old game app. PortHub then asks to uninstall it before installing the new build; the saves are kept.

Nothing here contains game files or Unity files. Both are supplied at build time, and `.gitignore` keeps them out.

## What you need

- **The game's Linux build**, from your own Steam library. Use the Steam console: `download_depot 311690 <linux depot>`, or switch the platform in Steam.
- **Unity 2017.4.27f1 Android Support**, the editor add-on from Unity's download archive. Extract it with 7-Zip; the folder this README calls `UNITY` is the one holding `Variations/`, `Apk/` and `Source/`.
- **Tools on the PC:** .NET 9 SDK, Python 3 with `UnityPy`, the Android SDK with Android Studio's JDK, and adb.

## Build steps

The examples use the Enter the Gungeon names.

1. **Lay out the game data** as the Android player expects it:
   ```
   python scripts/prepare.py <game>/EtG_Data UNITY apk-template/app/src/main/assets
   ```
   This copies the data and swaps in the Android builds of Unity's engine assemblies. It also adds Mono's `machine.config` and the player's built-in resources, and retargets the serialized files to Android.
   Then remove `assets/bin/Data/StreamingAssets` from the APK: bundles are read from storage instead (step 5).

2. **Build PortHub's sound player and patch the game's assemblies**:
   ```
   bash akplayer/build-dll.sh <game>/EtG_Data/Managed akplayer/out/PortHub.AkPlayer.dll
   cd patcher && dotnet build -o out
   PATCH_AKPLAYER=../akplayer/out/PortHub.AkPlayer.dll    PATCH_STREAMING=/sdcard/Android/data/dev.porthub.unitytest/files/StreamingAssets \
     dotnet out/patcher.dll patch <game>/EtG_Data/Managed ../apk-template/app/src/main/assets/bin/Data/Managed \
     AkSoundEngine,CSteamworks,sdkencryptedappticket
   ```
   In Git Bash, prefix the command with `MSYS_NO_PATHCONV=1`, or it rewrites the `/sdcard` path into a Windows path.
   `build-dll.sh` compiles the player against the game's own .NET 2.0 assemblies, using the C# compiler that comes with the .NET SDK.

   The patcher makes these changes:
   - **Native calls:** P/Invokes into the listed desktop-only libraries become managed stubs. Methods returning a Wwise `AKRESULT` return success.
   - **Command line:** `Environment.GetCommandLineArgs` and `CommandLine` return just the executable name.
   - **Bundles:** `Application.streamingAssetsPath` is pointed at storage. Async texture uploads can't read bundles from inside the APK.
   - **Sound (`PATCH_AKPLAYER=<dll>`):** each Wwise P/Invoke that has a matching method in `PortHub.AkPlayer.Native` is routed to it (89 for Enter the Gungeon), the rest are stubbed, and the DLL is copied next to the game's assemblies.
   - **Gungeon audio wait:** the foyer loader waits for a Wwise callback that never comes, so audio setup now reports that it finished.
   - **Gungeon intro text:** the game draws it into a texture cleared to pure red and merges it wherever the texture isn't exactly red. On this player some near-red pixels slipped through as a red line under the story cards. The patch has the text camera draw straight onto the image instead, the same way the game does when no merge is needed.
   - **Gungeon render textures:** the renderer reuses pooled scratch textures every frame, and some passes draw over what is already in them. On this player a reused texture kept old frames, which showed up as bullet trails and half-hidden bullets until a pause. Each one is now cleared when the game takes it. The lighting pass's sprite mask also uses its own depth buffer, cleared, instead of borrowing the main scene's.
   - **Gungeon fog-of-war:** the fog texture is created as RGBA32 instead of ARGB32. This player's Vulkan path uploads ARGB32 with its channels shuffled, which made every level black.
   - **Type scanning:** `Assembly.GetTypes()` goes through a helper that skips types which can't load on Android, such as `IntroMovieClipPlayer`, which uses a desktop movie API. Without it, FullInspector fails and enemies have no AI.
   - **Resolutions:** `Screen.resolutions` falls back to the current resolution. It is empty on Android, which crashed the options and pause menu.
   - **Controller layouts:** InControl's Android layouts name the Xbox buttons "Menu" and "View". The patcher relabels them Start and Back, the names games bind.
   - **Reference audio (`PATCH_WWISE_EXPORTS=<file>`):** for a local test build with Audiokinetic's own Android `libAkSoundEngine.so`, taken from the Wwise Unity Integration (2017.2.10 works with the game's 2017.2.5 banks). The file lists that library's exported names. Wwise calls stay real, and only calls the library lacks are stubbed. `SetBasePath` is also registered with `AddBasePath`, because Android Wwise otherwise only looks for banks inside the APK. Audiokinetic's files can't be shipped, so this is only a reference for PortHub's own player.
   - **Diagnostics:** environment variables turn on extra changes for debugging: `PATCH_NO_OCCLUSION`, `PATCH_NO_STENCIL`, `PATCH_KEYLOG` (logs every key) and `PATCH_TRACE`.
   - **Mix capture (`PATCH_CAPTURE=<path>`):** starts the sound engine's output capture during audio setup, to compare two players. PortHub's player writes a WAV file. Android Wwise reports success but writes nothing, even with the Profile library. To compare against real Wwise, use the device's screen recorder with device audio instead.

3. **Edit the settings file** (`assets/bin/Data/globalgamemanagers`). These edits are made in place, because a full UnityPy re-save corrupts the file:
   ```
   python scripts/patch_playersettings.py ggm ggm defaultScreenOrientation=4 allowedAutorotateToPortrait=false allowedAutorotateToPortraitUpsideDown=false mobileMTRenderingBaked=true AudioManager.m_DisableAudio=false
   python scripts/patch_buildsettings.py ggm enableDynamicBatching=false
   ```

4. **Copy in the engine and patch it.** From `UNITY`, take the files below:

   | From `UNITY` | To `apk-template/app/` |
   |---|---|
   | `Variations/mono/Release/Libs/armeabi-v7a/libmain.so` and `Variations/mono/Release/MonoLibs/armeabi-v7a/libmono.so` | `src/main/jniLibs/armeabi-v7a/` |
   | `Variations/mono/Release/Classes/classes.jar` | `libs/unity-classes.jar` |
   | `Source/com/unity3d/player/UnityPlayerActivity.java` | `src/main/java/com/unity3d/player/` |
   | `Apk/res` | `src/main/res` |

   Then patch the engine itself straight into the APK project:
   ```
   python scripts/patch_libunity.py UNITY/Variations/mono/Release/Libs/armeabi-v7a/libunity.so apk-template/app/src/main/jniLibs/armeabi-v7a/libunity.so
   ```
   The script makes 13 one-instruction changes, each one explained in the script:
   - forces the Vulkan renderer;
   - forces threaded rendering;
   - accepts Linux build targets;
   - skips a texture-upload wait that never ends;
   - stops gamepad buttons from also arriving as keyboard keys.

   It refuses any other libunity build.

   Copy the game's `EtG_Data/Plugins/x86_64/libAkSoundEngine.so` into the bank folder pushed in step 5 (`StreamingAssets/Audio/GeneratedSoundBanks/Linux/`). The player reads the Vorbis codebooks from it on first launch and caches them as `akcodebooks.bin`.

5. **Build, install and push the bundles:**
   ```
   cd apk-template && ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   adb push <game>/EtG_Data/StreamingAssets/. /sdcard/Android/data/dev.porthub.unitytest/files/StreamingAssets/
   ```
   The APK contains your game files: never share or commit it.

## Unity 2022 Windows builds (Stacklands)

Stacklands has no Linux build, and every one of its shaders exists only for Direct3D 11. The steps differ from Gungeon's in four places: the class libraries, the shaders, the controller, and the engine (no libunity patch).

**Status (2026-12-06):** boots, menus and the board draw correctly, cards and touch work, and the built-in controller is detected. Steam is stubbed (`SteamAPI_Init` fails and the game carries on).

**What you need**, besides the tools above:
- **Unity 2022.3.4f1 Android Support** (`TargetSupportInstaller/UnitySetup-Android-Support-for-Editor-2022.3.4f1.exe` in Unity's archive), extracted with 7-Zip. Below it is `UNITY`.
- **Unity 2022.3.4f1 Editor** for Windows, from the same archive. Only `Editor/Data/MonoBleedingEdge/lib/mono/unityjit-linux` is used; the rest can be deleted. Below it is `CLASSLIBS`.
- **Unity's HLSLcc** (MIT, `github.com/Unity-Technologies/HLSLcc`), cloned, and CMake with Visual Studio's C++ tools.

**Steps** (Git Bash, from `tools/unity-runner`):

1. **Lay out the data** with the Linux class libraries. A Windows build ships Mono class libraries that call Windows APIs:
   ```
   python scripts/prepare.py <game>/Stacklands_Data UNITY apk-template/app/src/main/assets CLASSLIBS
   ```
   For the serialized files of a Unity 2022 game, set `UNITY_VERSION=2022.3.4f1` for every script below: the files carry a stripped version (`2022.3f1`).

2. **Add OpenGL ES 3 shaders.** Build the translator once, then convert the shaders in place:
   ```
   shaderxlat\build.bat <HLSLcc clone>
   python scripts/unity_gles3.py shaderxlat/build/Release/shaderxlat.exe <work dir> \
     A/Resources/unity_builtin_extra A/resources.assets A/sharedassets0.assets A/sharedassets1.assets
   ```
   `A` is `apk-template/app/src/main/assets/bin/Data`. Keep copies of these four files before the first run: the script skips shaders that already have GLES3 programs, so to convert again, start from the copies.
   - **How it works:** for each D3D11 vertex/fragment pair, the script rebuilds the reflection chunk (RDEF) that Unity strips from the DXBC, using Unity's own parameter tables. `shaderxlat` (`shaderxlat/`, a small driver for HLSLcc) translates the pair into GLSL ES 3.0 laid out the way Unity's own GLES3 shaders are. The script then writes the programs and their parameters back as platform 9, next to the D3D11 ones. For Stacklands that is about 2,800 variants.
   - **Left out:** variants that use GPU instancing (struct parameters), storage buffers, or geometry/hull/domain stages. HLSLcc can't translate them without more reflection data. The player then reports "Desired shader compiler platform 9 is not available" for a few shaders (5 for Stacklands); nothing visible is missing.
   - **Upside-down picture:** the Post Processing package's copy passes flip their texture coordinates when compiled for Direct3D. The script cancels that flip in the vertex stage of `Hidden/PostProcessing/*` shaders (`FLIP_Y_SHADERS` overrides the pattern). Passes that take the flip from `_UVTransform` (Uber, FinalPass) get it from the player at run time and are left alone.
   - **Striped shadows:** Unity strips the texture precision along with the reflection data, and HLSLcc then samples every texture as `lowp`. The screen-space shadow pass rebuilt positions from that coarse depth in steps, which showed as wide horizontal bands when zoomed out in Stacklands. `shaderxlat` now marks every texture `highp`, as Direct3D samples them.
   - **Reversed depth in shadows:** the Direct3D shadow code also assumes reversed depth. Casters keep only a negative depth bias and clamp towards +w; the screen-space shadow pass reads an orthographic camera's depth as `1 - depth` and pushes points outside every cascade to z + 1. The script rewrites these to the GL form.

3. **Use OpenGL ES 3** in the settings file. The build lists only Direct3D 11 (`m_GraphicsAPIs=[2]`):
   ```
   python scripts/patch_buildsettings.py A/globalgamemanagers m_GraphicsAPIs=11 enableDynamicBatching=false
   ```

4. **Build the controller support and patch the assemblies:**
   ```
   bash androidinput/build-dll.sh <game>/Stacklands_Data/Managed androidinput/out/PortHub.AndroidInput.dll
   cd patcher && dotnet build -o out
   PATCH_PERSISTENT=/storage/emulated/0/PortHub/Stacklands/Saves \
   PATCH_ANDROID_INPUT=../androidinput/out/PortHub.AndroidInput.dll dotnet out/patcher.dll patch \
     <game>/Stacklands_Data/Managed ../apk-template/app/src/main/assets/bin/Data/Managed \
     steam_api64,sdkencryptedappticket64,cimgui,NVUnityPlugin
   ```
   - **Controller (`PATCH_ANDROID_INPUT=<dll>`):** a desktop build's copy of the Input System has its Android support compiled out, so the controllers the Android player reports match no layout and never appear. `PortHub.AndroidInput` (`androidinput/`) registers a Gamepad layout for the player's Android controller state. Controllers that report hat axes, like the Retroid's, read the d-pad from the hat. The patcher calls it at the end of the Input System's plugin setup and copies the DLL next to the game's.
   - **Saves (`PATCH_PERSISTENT=<dir>`):** `Application.persistentDataPath` becomes that folder in shared storage, so saves outlive the app and PortHub can copy Steam Cloud saves there. In Git Bash, add `MSYS2_ENV_CONV_EXCL=PATCH_PERSISTENT`, or it turns the path into a Windows one.
   - **ImGui:** with `cimgui` stubbed, the UImGui debug overlay's components would throw every frame, so their Unity messages (`Update`, `OnEnable`...) return at once.

5. **Copy in the engine unpatched.** From `UNITY`: `Variations/mono/Release/Libs/armeabi-v7a/*.so` and `Variations/mono/Release/MonoLibs/armeabi-v7a/*.so` to `src/main/jniLibs/armeabi-v7a/`, `Variations/mono/Release/Classes/classes.jar` to `libs/unity-classes.jar`, `Source/com/unity3d/player/UnityPlayerActivity.java`, and `Apk/res`. `patch_libunity.py` is only for the Unity 2017 player.

6. **Build and install** under the game's own name. `-force-gles30` reaches the player through `RunnerActivity`, which passes `-PunityArgs` to Unity as its command line:
   ```
   cd apk-template && ./gradlew assembleDebug -PappId=dev.porthub.stacklands -PappLabel=Stacklands -PunityArgs=-force-gles30 \
     -PsavesDir=/storage/emulated/0/PortHub/Stacklands/Saves
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

**Caveats:**
- **Saves:** with `-PsavesDir` (the same folder as `PATCH_PERSISTENT`), the launcher (`SavesActivity`) asks for storage access before the game starts. Saves from an earlier build in the app's own folder are copied over once, while the shared folder is empty. In Git Bash, run gradle with `MSYS2_ARG_CONV_EXCL="*"`.
- **Steam Cloud:** PortHub's `stacklands-unity` recipe maps `%WinAppDataLocalLow%sokpop/Stacklands/` to `Internal storage/PortHub/Stacklands/Saves`. With the app installed, the cloud button on the game's page copies the PC's save there, backing up any file it replaces. It's download only: progress made on the device doesn't go back to Steam.
- The Spirits DLC (an asset bundle in `Spirits_DLC/PC`) hasn't been tried.
- `adb shell input` key events for the d-pad don't reach the gamepad through Android's virtual device; buttons do. The Retroid's own d-pad uses the hat.

## Bomb Rush Cyberfunk (Windows, Unity 2021)

Bomb Rush Cyberfunk (Steam app 1353230) is a Windows build of Unity 2021.3.20f1 (Mono). Its shaders exist only for Direct3D 11, like Stacklands', and the steps are the same except for the points below.

**Status (2026-12-06):** plays on the Retroid Pocket 5, tested by the user. The menus, a new game, and the prologue with its outlines and cel shading all work, and saves are written. The built-in controller works fully (sticks, triggers, Start and Select) through Rewired, with no add-on.

**What you need:** Unity 2021.3.20f1's Android Support (`download_unity/577897200b8b/TargetSupportInstaller/UnitySetup-Android-Support-for-Editor-2021.3.20f1.exe`), and the same version's Windows Editor for `MonoBleedingEdge/lib/mono/unityjit-linux`. Use `UNITY_VERSION=2021.3.20f1` with the scripts.

**What's different:**
- **Asset bundles:** almost all of the game, its shaders included, is in 87 bundles in `StreamingAssets/Assets`. `unity_gles3.py` takes bundles as well as serialized files: it adds GLES3 programs to their shaders, marks their files as Android builds (the player refuses bundles built for Windows), and writes them back LZ4-compressed. That comes to about 44,000 variants. The game lists the bundle folder on disk, so the bundles can't stay inside the APK. Copy the converted `StreamingAssets` folder, including `Languages/`, to `Internal storage/PortHub/Bomb Rush Cyberfunk/StreamingAssets`, and patch with `PATCH_STREAMING` pointing there.
- **Unity 2021 shaders:** the keyword mask is kept per pass, not per stage. The script and `patcher/Gles3.cs` handle both layouts.
- **`boot.config`:** remove the `gfx-enable-gfx-jobs` and `gfx-enable-native-gfx-jobs` lines. Set `m_GraphicsAPIs=11`: the build lists Direct3D 11 and OpenGL Core.
- **Steam:** the game only has a Steam platform layer. With `steam_api64` stubbed, the patcher:
  - stops `SteamManager` from quitting when `SteamAPI_Init` fails;
  - turns Steamworks.NET's "not initialized" checks (`InteropHelp.TestIfAvailable*`) into no-ops;
  - empties `CallbackDispatcher.RunFrame`, which throws "Callback dispatcher is not initialized" when the game pumps Steam callbacks while waiting for its saves on pause;
  - swaps the game's Steam Input controller identification for its plain Rewired handler;
  - sends every Steam Cloud save and load to the local copy, `<PATCH_PERSISTENT>/SaveData/<file>` (`AFileTransaction.IsLocal` returns true).
- **Rewired (controllers):** Rewired learns its platform from its `InputManager` script, which is compiled into the game with per-platform `#if` blocks. A Windows build reports Windows, so Rewired skipped its Android controller definitions. The Retroid's pad ("Xbox Wireless Controller") then became an unknown joystick, with inverted Y and no triggers, Start or Select. The patcher makes `Rewired.InputManager.DetectPlatform` report Android (7). Rewired then recognizes the pad as an Xbox One controller. This applies to any Rewired game.
- **Libraries to stub:** `steam_api64,sdkencryptedappticket64,XGamingRuntimeThunks,Microsoft.Xbox.Services.141.GDK.C.Thunks,sycoforge_imaging,NVUnityPlugin,XCurl`.
- **Build:** `-PappId=dev.porthub.bombrush "-PappLabel=Bomb Rush Cyberfunk" -PunityArgs=-force-gles30 "-PsavesDir=/storage/emulated/0/PortHub/Bomb Rush Cyberfunk/Saves"`.
- **Steam Cloud:** the game writes its saves through the cloud API, so the cloud file names have no folder. The `bomb-rush-cyberfunk-unity` recipe maps every cloud file (empty `cloud` prefix) into `Saves/SaveData`.

**Shader fixes for this game:** `unity_gles3.py` turns GPU instancing off on every material (`m_EnableInstancingVariants`), because HLSLcc can't translate the instanced variants ("struct params not supported"). Without instancing the game uses the plain variants, which translate. It also copies `flat`/`centroid` from the fragment inputs onto the matching vertex outputs, since GLSL ES needs both stages to agree (this fixed the `Hidden/UIElements/EditorUIE` link error).

**Resolution:** Android lists display modes in the panel's natural orientation, so on a portrait-panel handheld (Retroid Pocket 5) `Screen.resolutions` gives only 1080x1920. A game that applies it from its video menu gets a portrait surface squeezed into the landscape screen. The patcher's shims turn every listed resolution landscape and swap a portrait width and height passed to `Screen.SetResolution`. When Android offers only the native size, the list also gets 1600x900 and 1280x720 (same shape), so a game's resolution option can trade sharpness for speed.

**PortHub's settings:** `GameActivity` puts the player's choices in the environment as `PORTHUB_HEIGHT` and `PORTHUB_FPS`. The shims for `Screen.SetResolution`, `QualitySettings.vSyncCount` and `Application.targetFrameRate` use them in place of the game's values. A game that never makes those calls can't be changed this way, so the patcher prints a `setting:` line for each one that applies.

**Known gaps:** the instanced variants and the storage-buffer variants of `Particles/Standard` and the post-processing debug shaders are still untranslated. Materials no longer ask for the first, and GLES 3.0 never picks the second. Scripts that call `Graphics.DrawMeshInstanced` would still miss them. To test with adb, send buttons with `input gamepad keyevent`: plain `input keyevent` arrives as a new controller rather than as a button press.

## Slime Rancher (Windows, Unity 2019.4)

Slime Rancher (Steam app 433340, recipe `slime-rancher-unity`) is a Windows build of Unity 2019.4.29f1 (Mono) with Direct3D 11 shaders. The steps are Bomb Rush Cyberfunk's, except for the points below.

**What's different:**
- **Class libraries:** 2019.4's Linux Editor has them in `unityjit`, without `-linux`. The folder sits in the first 50 MB of the archive. The Android player has no `libmono-native.so`.
- **Shaders:** 2019.4 keeps each program's parameters on the program itself and has no platform list or editor hash on the pass. The player refuses a GLES 3 shader unless every vertex program has a fragment entry with the same keywords, so `patcher/Gles2020.cs` adds empty ones. Without them everything is pink.
- **LZMA bundle:** the credits are in an LZMA-compressed bundle. `patcher/Lzma.cs` reads it, and it is written back with LZ4.
- **Realtime lighting:** the files in `GI/` end in `.sse`. The ARM player asks for `.neo`, so `prepare` renames them.
- **Controllers:** InControl reads the Windows version to choose its layouts. The patcher makes it report Android and turns off its XInput and native managers.
- **Resolution:** the game starts at 800x600 when there is no profile, and otherwise uses the size in the profile, which may come from a PC through Steam Cloud. The patcher uses the screen's own size for the default, for sizes larger than the screen and for other shapes.
- **Crash reports:** the game sends errors to its developer through Sentry. The patcher switches that off, because errors from this port aren't theirs to fix.
- **Libraries to stub:** `steam_api64,rail_api,discord-rpc,InControlNative,XInputInterface64,XGamingRuntimeThunks,Microsoft_Xbox_Services_141_GDK_C_Thunks,user32,kernel32`.

**Known gaps:** some instanced variants of the GlitchVoxels, RecolorX8 PaintTri and legacy Diffuse and VertexLit shaders aren't translated.

## Darkwood (Linux, Unity 2021)

Darkwood 1.4.2 (recipe `darkwood-unity`) is a Unity 2021.3.30f1 Mono game. The Linux depot (274523) suits the runner well:
- **Class libraries:** Linux builds already have Linux Mono libraries, so no Editor download is needed. Their `MonoBleedingEdge/etc` is inside the data folder.
- **Shaders:** they include Vulkan programs, so `BuildSettings.m_GraphicsAPIs=21` (Vulkan) is enough and nothing is converted. Most textures are DXT, so the GPU has to support BC textures in Vulkan (Adreno does).
- **Size:** the game streams 4.1 GB from `.resS` and `.resource` files, too much for an APK. With `streamsInShared`, the patcher's `streams` command copies them to `Internal storage/PortHub/Darkwood/Data` and writes their full paths into the Texture2D, AudioClip, VideoClip and similar objects that use them. Files over 1.9 GB are split between objects, so offsets stay under 2 GB in the 32-bit player. With `PREP_STREAMS=1`, `prepare` leaves these files in the game folder and `streams` reads them from there (its fourth argument); a rebuild keeps the parts that are already stored.
- **Frame rate:** Android players run at 30 fps unless the game sets a target. `frameRate` (`PATCH_FPS`) sets one wherever the game sets its vsync option.
- **Gamepad:** the game switches between gamepad and keyboard prompts by what was used last, and Unity's Android player also reports Start as Return and the shoulders as Shift. `noPadKeyboardKeys` (`PATCH_PADKEYS`) makes Rewired see no keyboard keys while a gamepad button is down; `noPadFallbackKeys` drops Android's own.
- **Memory:** on devices with 6 GB or more the game stops unloading textures and sounds, which is risky in a 32-bit process. `gameArgs` (`PATCH_ARGS`) passes its own `-forceTexUnload -forceAudioUnload` options.

The videos are VP8 and play in Unity's software decoder. The log's "Could not find material Hidden/VideoDecodeAndroid" doesn't affect them.

## Ori and the Blind Forest: Definitive Edition (Windows, Unity 5.3)

Ori DE (Steam app 387290) is a Windows build of Unity 5.3.2f1 (Mono, .NET 2.0 profile). Its 8.9 GB of data is too big for an APK, and Unity 5's player differs from 2017's in several ways. The `ori-de-unity` recipe does all of the following on the device.

**Status (2026-12-09):** plays on the Retroid Pocket 5, tested by the user, with the Release player: controls, the glow effects, and saving all work. The first start takes about 2 minutes while the Adreno driver compiles the game's shader prewarm list. Later starts are much faster (driver cache).

**What you need:** Unity 5.3.2f1's Android Support, the Mac package (`download_unity/e87ab445ead0/MacEditorTargetInstaller/UnitySetup-Android-Support-for-Editor-5.3.2f1.pkg`, 95 MB, armeabi-v7a only). Mono's class libraries come with the game (`Managed/`), so no Editor download is needed.

**What's different:**
- **Unity 5's player:** `UnityPlayer(ContextWrapper)` has no `start/stop/lowMemory/destroy`. `GameActivity` detects this and drives it the Unity 5 way. The APK needs the package's `Apk/assets/bin/Data/settings.xml` and `splash.png`: without `splash.png` the player crashes in its first frame.
- **Data in zips:** Unity 5's player won't read its data from a plain folder. It reads uncompressed zips with entries under `assets/bin/Data/`, mounted through `UnityPlayer.nativeFile`. Several can be mounted: lookups go through all of them, and the data path comes from the last. With `dataZips`, `UnityBuilder` moves the prepared data into zips under 2 GB each, in `Internal storage/PortHub/<game>/Data/data<n>.zip`, and writes `data=<zip>|<zip>...` into `porthub.properties`.
- **Unity 5.3 shaders:** these have no parameter tables: the player finds uniforms and attributes by name when it links the program. `scripts/unity53_gles3.py` (and `patcher/Gles53.cs`, used by `gles3` for 5.x files) translates the D3D11 programs with HLSLcc, turns its `hlslcc_mtx4x4` arrays into `mat4`, and rebuilds the serialized file itself, because UnityPy can't write format 15. All 3823 shaders translate (4077 variants). Recipe `gles3` entries may use `*`, as in `level*` or `sharedassets*.assets`.
- **Serialized format 14–16:** `UnityFile.cs` and the settings reader handle the older type and object entries. `layouts-5.3.json` has the 5.3 settings layouts.
- **32-bit display:** the build asks for a 16-bit (RGB565) display with no alpha. This gives a striped dither that looks like CRT scanlines, and glow effects come out far too bright without destination alpha. Fix with `use32BitDisplayBuffer=true`.
- **Controller:** the game reads Xbox pads through `J2i.Net.XInputWrapper` (XInput P/Invoke). `xinput/XboxController.cs` is a stand-in with the same API that reads Unity's joystick axes and buttons (Android order). The patcher puts it in place of the game's DLL (`PATCH_REPLACE`). Build it with `xinput/build-dll-stubs.sh <.NET 2.0 framework dir> <out.dll>`, with no game or Unity files.
- **Saves:** `OutputFolder.get_AppData` returns `PATCH_PERSISTENT`, and the game adds `Ori and the Blind Forest DE/`.
- **Libraries to stub:** `AVProWindowsMedia,user32,kernel32,xinput9_1_0,SteamworksNative,sdkencryptedappticket`. `StreamingAssets` holds only the extras' trailers (`.avi`, which Unity's Android player can't play), so the recipe doesn't copy it.

**Known gaps:** the extras' videos; no Steam achievements; `PerformanceTestManager` logs a harmless `IOException`.

## Sound player (`akplayer/`)

A managed C# replacement for Wwise, compiled for .NET 2.0 so it runs on the game's own Mono.
- `src/`: reads the banks (v128) and decodes their media: IMA ADPCM and Wwise Vorbis. It also runs events, containers, switches, states, game parameters, music playlists and transitions, 3D attenuation and panning, and the volume, pitch and filter actions.
- `unity/`: `Native.cs` stands in for the game's Wwise calls, including the callbacks. `Mixer.cs` plays the mix through Unity's own audio output. That output only works if the settings edit in step 3 turns Unity audio back on.
- `dump/`: a PC test tool (`akdump`). It describes what a bank contains, plays events to a WAV file (`play`), and runs every event to check for errors (`allevents`).
- **Debug log:** create an empty file named `akdebug` in the bank folder on the device. The player then logs every event, state and global game-parameter change to logcat. Delete the file to turn the log off.

## Analysis tools

- `inspect/`: a Mono.Cecil inspector. It can list a type's members, dump a method's IL, find names, references and string literals, list assembly references, and print enum values.
- `scripts/survey.py`: summarises a game's serialized files, including object types, shader platforms and texture formats.
- `scripts/elfsym.py`, `unitydis.py`, `blxref.py`, `xref.py`, `vtcall.py`, `find_global.py`: symbol lookup, disassembly (Capstone) and cross-references for `libunity.so`, using the matching `libunity.sym.so` from `Variations/mono/Release/Symbols`.
