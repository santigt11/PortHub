# Third-party notices

PortHub is licensed under the GNU General Public License v3.0 (see [LICENSE](LICENSE)). It includes or links the
following third-party software, each under its own licence. All of them are compatible with GPL-3.0.

## Libraries in the app

| Component | Licence | Source |
| --- | --- | --- |
| JavaSteam, JavaSteam DepotDownloader | MIT | https://github.com/Longi94/JavaSteam |
| Protocol Buffers (protobuf-java) | BSD-3-Clause | https://github.com/protocolbuffers/protobuf |
| Bouncy Castle (bcprov) | MIT (Bouncy Castle Licence) | https://www.bouncycastle.org |
| XZ for Java | 0BSD | https://tukaani.org/xz/java.html |
| zstd-jni | BSD-2-Clause | https://github.com/luben/zstd-jni |
| OkHttp | Apache-2.0 | https://github.com/square/okhttp |
| Kotlin coroutines, kotlinx.serialization | Apache-2.0 | https://github.com/Kotlin |
| AndroidX, Jetpack Compose | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| ZXing core | Apache-2.0 | https://github.com/zxing/zxing |
| Coil | Apache-2.0 | https://github.com/coil-kt/coil |
| apksig | Apache-2.0 | https://android.googlesource.com/platform/tools/apksig |
| R8 | BSD-3-Clause | https://r8.googlesource.com/r8 |

## Native libraries in the app

| Library | Built from | Licence |
| --- | --- | --- |
| `libhactool.so` | hactool (`tools/build-hactool.sh`); full licence in `app/src/main/assets/hactool-LICENSE.txt` | ISC |
| `libshaderxlat.so` | `tools/unity-runner/shaderxlat` + Unity's HLSLcc (https://github.com/Unity-Technologies/HLSLcc) | MIT (HLSLcc) |
| `libporthub_macos.so` | `tools/macos-runner`; its shader translator uses dxil-spirv (https://github.com/HansKristian-Work/dxil-spirv) with the bc-decoder, glslang SPIR-V builder and SPIRV-Headers code it bundles | MIT (dxil-spirv, bc-decoder, SPIRV-Headers), BSD-3-Clause (glslang SPIR-V builder) |
| `libc++_shared.so` | The Android NDK's LLVM libc++, used by `libporthub_macos.so` | Apache-2.0 with LLVM exception |
| `libgpuprobe.so`, `libhook_impl.so`, `libmain_hook.so` | `tools/gpu-probe` and AdrenoTools (https://github.com/bylaws/libadrenotools, commit `8fae8ce`, with linkernsbypass), which is also part of `libporthub_macos.so` and `libporthub_kdvkshim.so`; full licence in `app/src/main/assets/adrenotools-LICENSE.txt` | BSD-2-Clause (AdrenoTools, linkernsbypass) |
| `libporthub_keepdriving.so`, `libporthub_kdvkloader.so`, `libporthub_kdvkshim.so` | `tools/keepdriving-runner`; `libporthub_keepdriving.so` embeds Box64 v0.4.4 (https://github.com/ptitSeb/box64, full licence in `app/src/main/assets/keepdriving/Box64-LICENSE.txt`) and PortHub's PE loader/Win32 shims, and `libporthub_kdvkshim.so` adds AdrenoTools with linkernsbypass | MIT (Box64), BSD-2-Clause (AdrenoTools, linkernsbypass) |
| `libporthub_itb.so` | `IntoTheBreach-Port/runner` (Box64 embedded ELF runner, SDL2 stand-in, glibc compat and `bxembed`; full Box64 licence in `app/src/main/assets/itb/Box64-LICENSE.txt`) | MIT (Box64 and runner sources) |
| `libgl4es.so` | `IntoTheBreach-Port/third_party/gl4es` (gl4es); full licence in `app/src/main/assets/itb/gl4es-LICENSE.txt` | MIT |
| `libporthub_mono64.so`, `libporthub_monoboehm.so`, `libporthub_mononative.so`, `libporthub_monoposix.so` | `tools/unity-runner/mono64`: Unity's Mono (https://github.com/Unity-Technologies/mono, `327211d`) with its garbage collector (https://github.com/Unity-Technologies/bdwgc, `f0abb33`) and native helpers from corefx (https://github.com/mono/corefx, `5b4edb9`); full licences in `app/src/main/assets/mono64-LICENSE.txt` | MIT, with BSD parts, the collector's own permissive licence and zlib |
| `libunityprep.so` | `tools/unity-runner/patcher`, compiled with .NET Native AOT; uses Mono.Cecil (https://github.com/jbevain/cecil) and K4os.Compression.LZ4 (https://github.com/MiloszKrajewski/K4os.Compression.LZ4) | MIT (.NET runtime, Mono.Cecil, K4os LZ4) |
| `libmistriamods.so` | `tools/mistria-mods`, compiled with .NET Native AOT from Mods of Mistria Installer (https://github.com/Garethp/Mods-of-Mistria-Installer, v0.19.0-beta-1); uses Tomlyn, Newtonsoft.Json, SharpCompress, Esprima and SixLabors.ImageSharp | GPL-3.0 (Mods of Mistria Installer), MIT (.NET runtime, Tomlyn, Newtonsoft.Json, SharpCompress), BSD-3-Clause (Esprima), Apache-2.0 under the Six Labors Split License (ImageSharp, for open source) |

No graphics driver is part of PortHub. The player adds driver packages themselves.

## Other

- `app/src/main/assets/keepdriving/dxvk/{dxgi.dll,d3d11.dll}` are DXVK 3.2.1 (https://github.com/doitsujin/dxvk), zlib/libpng licence; full licence in `app/src/main/assets/keepdriving/dxvk/LICENSE.txt`.
- `app/src/main/assets/itb/x64/{libstdc++.so.6,libgcc_s.so.1}` are GCC runtime libraries (GPL-3.0-or-later with the GCC Runtime Library Exception 3.1); notice in `app/src/main/assets/itb/libstdc++-LICENSE.txt`.
- `app/src/main/assets/itb/{gl4es-LICENSE.txt,Box64-LICENSE.txt}` cover the ITB runner's gl4es and Box64 components; FMOD libraries are not shipped in PortHub (they are fetched at setup with `FmodFiles` from a pinned public archive, like Hades).
- `app/src/main/assets/ports/pop-*-controls.dex` are each two classes of pop-sot-android and pop-ww-android (https://github.com/Cleverdee, MIT, Copyright (c) 2026 Dhaiwat Pandya) with the changes in `tools/pop-controls/controls.patch`; full licence in `app/src/main/assets/ports/pop-sot-LICENSE.txt`.
- `godot/godot-*.apk` in PortHub's assets (`tools/godot-runner/template`) has the Java side of Godot Engine (https://godotengine.org, MIT, Copyright (c) 2014-present Godot Engine contributors, Copyright (c) 2007-2014 Juan Linietsky, Ariel Manzur), the Kotlin standard library and AndroidX (Apache-2.0). Godot's engine library is downloaded to the device from Maven Central.
- For games that need them, the device also downloads Godot Jolt (https://github.com/godot-jolt/godot-jolt, MIT, Copyright (c) Mikael Hermansson and Godot Jolt contributors) from its own releases, and for Godot games written in C# the .NET 8 runtime for Android (https://github.com/dotnet/runtime, MIT, Copyright (c) .NET Foundation and Contributors) from NuGet. Neither is in PortHub.
- `tools/unity-runner/patcher/layouts-*.json` are Unity type layouts taken from UnityPy (https://github.com/K0lb3/UnityPy, MIT).
- The Gradle wrapper (`gradlew`, `gradle-wrapper.jar`) is Apache-2.0.
- Catalog data © OpenPortsGames contributors, CC BY 4.0 (https://openportsgames.com), loaded at runtime.
- Store, system and console logos (`app/src/main/res/drawable/logo_*.xml`) are from Simple Icons 9.0.0 (https://simpleicons.org), CC0 1.0.
  The logos are trademarks of their owners and only say which store, system or console is meant.
- Console covers are loaded at runtime from libretro-thumbnails and the Nintendo eShop CDN; none are bundled.

PortHub contains no game code or game data. Ports it installs are separate apps under their own licences. PortHub
forks keep their upstream licences, and so do runners that PortHub downloads to the device (such as Unity's and
Godot's Android players).
