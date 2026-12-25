# IL2CPP loader

Runs Unity games whose Windows build is IL2CPP (code compiled into `GameAssembly.dll`) on Unity's own arm64
Android player. The engine, rendering, audio and input are Unity's native Android code. Only the game's code,
`GameAssembly.dll`, is x86-64. It runs translated by [Box64](https://github.com/ptitSeb/box64) (MIT), which is
built into the loader.

The loader is a `libil2cpp.so` that the player loads in place of its own IL2CPP runtime. libunity calls the il2cpp
API on it as usual. Most calls are forwarded to the same exports of `GameAssembly.dll`. The rest are handled in
`bridge.c`.

## Pieces

| File | What it does |
|---|---|
| `src/embed.c` | Starts Box64 inside the process. Calls into x86 code, and gives x86 code entry points into native code. |
| `src/peload.c` | Maps `GameAssembly.dll` and binds its imports to the shim. |
| `src/shim_core.c`, `src/shim_misc.c` | The Win32 API GameAssembly uses (threads, memory, files, time and so on), on Android. Windows paths `C:\...` map to the game folder. Android paths written by .NET's path rules stay as they are. |
| `src/seh.c` | Windows structured exceptions and thread suspension, which IL2CPP's exceptions and GC need. |
| `src/bridge.c` | The il2cpp API libunity sees. Internal calls (engine functions the game calls) are marshalled from Windows x64 to arm64 using each method's signature from the game's metadata. OBB mounting, data paths, extra screen resolutions. |
| `src/gamepad.inc` | Registers an Android gamepad layout with the game's Windows-built Input System, which has none. |
| `src/plugins.c` | The game's native plugins: FMOD goes to FMOD's arm64 libraries, or a silent stand-in when they're missing. A Steam stand-in: without `steamid=` it says Steam isn't there, with it the game gets the player's own SteamID for its save folder. It says the player owns the game only after Steam confirmed that to PortHub, and never yes to other apps or DLC. |
| `src/ncall.S` | Calls a native function with registers and stack filled in. |
| `api-2020.3.txt`, `gen.py` | The il2cpp exports libunity 2020.3 looks up. `gen.py` generates the forwarding code from them. |

## Settings

PortHub writes `il2cpp.properties` into the game folder (`Android/data/<package>/files/game`):

```
data=Game_Data          the game's data folder (default: the folder ending in _Data that holds il2cpp_data)
pad=gamepad             gamepad face buttons: gamepad (A = buttonSouth) or incontrol (rotated for InControl games)
banks=/path             FMOD banks folder (default: <game folder>/<data>/StreamingAssets)
obbVersion=1            version code in the OBB names (main.<v>.<package>.obb, patch.<v>.<package>.obb)
fmodVersion=0x00020203  FMOD version the silent stand-in reports
trace=icalls[:Name],api,input,fmod,mb   debug logging (logcat tag porthub-il2cpp)
steamid=7656119...      SteamID64 the Steam stand-in reports (games name save folders after it)
persistent=/path        Application.persistentDataPath
fps=30                  frame-rate cap when PortHub's Game settings (PORTHUB_FPS) doesn't set one (0 or absent: the game's own)
patch=<rva>:<old hex>:<new hex>[;...]   byte patches to GameAssembly.dll, applied only where the old bytes match
computeBuffers=cpu      keep ComputeBuffers in memory and draw DrawMeshInstancedIndirect as a procedural draw
```

`computeBuffers=cpu` is for GLES 3.0, which has no storage or indirect-argument buffers. At each indirect draw the
buffer bound to the material is copied into `_InstanceTex` (RGBA32F, 1024 texels a row) and the draw becomes
DrawMeshInstancedProcedural; the shader needs a GLES program that reads its instances from there (the patcher's
`GlesOverrides.cs`).

The game folder also holds `GameAssembly.dll`, `<data>/il2cpp_data` and `stub-x64`. The engine's data goes in the
OBB files.

Two switches in the APK's `porthub.properties` are for these games: `fmod=on`, which loads FMOD's arm64 libraries
before the player starts, and `hatDpad=on`, which sends hat-axis D-pads as D-pad keys.

`fps` is the frame-rate limit of PortHub's Game settings page: the runner sets `PORTHUB_FPS` from the bridge
(BridgeProvider), and the loader turns the game's `QualitySettings.vSyncCount` into `vSyncCount = 0` plus
`Application.targetFrameRate = fps` (the same thing the Mono shims do). Without it the game's own V-Sync and
refresh-rate mode decide the frame rate.

`GameActivity` tells the loader two things through files in the app's private `files` folder: `il2cpp_root` (the game
folder) and `il2cpp_steam` (the app Steam confirmed, or 0). Don't use `setenv` from Java for this: it made about one
start in ten crash while Box64 read the environment.

## Building

```
NDK=<android-ndk-r27c> BOX64=<box64 v0.4.4 source> ./build.sh
```

Box64 is the unmodified v0.4.4 release. `build.sh` configures it the first time with `ANDROID=1 ARM_DYNAREC=ON`,
`RelWithDebInfo`, Android API 30. The output is `out/libil2cpp.so` and `out/stub-x64`.

## Unity versions

Tested with Unity 2020.3.17f1 (TUNIC) and 2023.2.22f1 (Megabonk), with one loader: the
forwarded API is the union of the `api-<version>.txt` lists. Another Unity version needs its own list, taken from that version's
libunity imports.

For Unity 2023 the loader also patches libunity's AudioSettings.Mobile mute callbacks, which Windows builds strip
(each patch checks the expected bytes first), and answers Screen.GetDisplayLayout / GetMainWindowDisplayInfo, which
the Android player lacks, with the one screen.

libunity mounts OBB files too late for the engine's first data reads, so the loader mounts them itself. It finds
libunity's internal zip-mount function by scanning for the code that logs "Unable to open/read zip file!", so no
build-specific address is needed.
