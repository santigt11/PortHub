# Mono for 64-bit Android

A trial for the Unity games that are 32-bit only (issue 23; plan and findings in `docs/backlog.md`). Unity ships Mono for 32-bit Android only, and
its 64-bit player runs only games compiled with IL2CPP. Here the 64-bit player gets a `libil2cpp.so` that is really Mono, so it runs a game's own C#
files. PortHub offers several games this way (`unity.others` in `recipes.json`, `mono64`): by itself on devices that only run 64-bit apps, and as a choice in the
game's Advanced settings elsewhere.

| File | What it does |
|---|---|
| `build.sh` | Builds Unity's Mono and its helper library for arm64 |
| `src/bridge.c` | The functions the engine asks for that Mono has in another form, and start-up |
| `gen.py`, `api.txt` | The rest are the same function under another name: `gen.py` writes those jumps from the list of what the engines look up (Unity 2019.4, 2021.3 and 2022.3) |
| `build-bridge.sh` | Builds `libil2cpp.so` from both |

## Build

On Linux (done on Ubuntu 24.04, in Docker) with `autoconf automake libtool libtool-bin pkg-config gettext bison make python3` and the Android NDK r27:

- `Unity-Technologies/mono`, branch `unity-2021.3-mbe`, commit `327211d7f29f5628582ac7962d97aee9db8d63ec`
- `Unity-Technologies/bdwgc`, commit `f0abb338ad0356f03e72f831460e061103157d4a`
- `mono/corefx`, commit `5b4edb9b0a721aed60c9c8ddeed441bdd7451e42` (only `src/Native`)

```sh
NDK=/path/ndk MONO=/path/mono BDWGC=/path/bdwgc COREFX=/path/corefx WORK=/path/work ./build.sh
NDK_BIN=/path/ndk/toolchains/llvm/prebuilt/linux-x86_64/bin MONO_LIB=/path/work/libmono64.so ./build-bridge.sh
```

PortHub ships the results in `app/src/main/jniLibs/arm64-v8a`, stripped (`llvm-strip`): `libil2cpp.so` as `libporthub_mono64.so`, `libmonoboehm-2.0.so` as
`libporthub_monoboehm.so` `libmono-native.so` as `libporthub_mononative.so` and `libMonoPosixHelper.so` as
`libporthub_monoposix.so`. The licences (MIT with some BSD parts) are in
`app/src/main/assets/mono64-LICENSE.txt`.

`build-bridge-2017.sh` builds the same `bridge.c` against Unity 2017.4's Mono (`libmonobdwgc-2.0.so`) as
`libporthub_mono64_2017.so`, for the `Mono64Spec` 2017 games (Blasphemous): the bridge reads `UA_MONO64_MANAGED`,
uses the game's `etc/mono/config` when it ships one, loads FMOD through `libfmodshim.so`, and stubs the newer
API the 2017 runtime lacks. `gen.py --optional` turns each missing Mono function into a zero-returning stub.

## App

The same app as the 32-bit runner's, with the player from `Variations/il2cpp` (`libmain.so`, `libunity.so`, `classes.jar`) and, in `lib/arm64-v8a`,
`libil2cpp.so`, `libmonoboehm-2.0.so` and `libmono-native.so` and `libMonoPosixHelper.so`. The engine unpacks the APK's `Managed` folder to `Android/data/<package>/files/il2cpp`
when `assets/bin/Data/unity_app_guid` changes, and names it with `il2cpp_set_data_dir`: that's where Mono reads the game's C# files.

`libMonoPosixHelper.so` is what Mono needs for `GZipStream` and `DeflateStream`.

## Test

`test/Test.cs` is a C# program for the parts a game leans on, `host.c` starts it, and `helper.c` stands in for `libmono-native`. Compile `Test.cs`
against a Unity 2021.3 game's own `mscorlib.dll`, `System.dll` and `System.Core.dll`, and `host.c` and `helper.c` with the NDK, then from `adb shell`:

```sh
./host libmono64.so <folder with the three dlls> Test.exe libhelper.so libMonoPosixHelper.so
```

`test/ingame.c` runs the same program inside a running game, next to the engine's own signal handling. Compile `Test.cs` as a library with
`DllImport("il2cpp")` instead of `"helper"`, add `ingame.c` to the sources in `build-bridge.sh`, call `selftest(managed)` at the end of the start-up
function in `bridge.c`, and put `Test.dll` next to the unpacked folder (`files/Test.dll`). The result is in logcat under `selftest`.
