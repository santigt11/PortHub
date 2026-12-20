#!/bin/sh
# Builds PortHub's libvulkan.so proxy and its preload helper for the Unity runner. Needs the NDK and AdrenoTools
# at commit 8fae8ce254dfc1344527e05301e43f37dea2df80 with its linkernsbypass submodule.
#   ANDROID_NDK=<path> ADRENOTOOLS=<checkout> ./build.sh
# Writes ../../app/src/main/jniLibs/arm64-v8a/libporthub_vkproxy.so (installed as libvulkan.so in Unity games)
# and libporthub_vkloader.so (JNI helper GameActivity uses to preload it with RTLD_GLOBAL).
set -e
cd "$(dirname "$0")"
: "${ANDROID_NDK:?set ANDROID_NDK to the Android NDK}"; : "${ADRENOTOOLS:?set ADRENOTOOLS to a libadrenotools checkout}"
bin=$(ls -d "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin | head -1)
at=$ADRENOTOOLS; ns=$at/lib/linkernsbypass
out=${BUILD:-out}; mkdir -p "$out"
cxx="$bin/clang++ --target=aarch64-linux-android26 -std=c++20 -O2 -fPIC -fvisibility=hidden -I$at/include -I$at -I$ns -I$ANDROID_NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include"
$cxx -c "$at/src/driver.cpp" -o "$out/driver.o"
$cxx -c "$ns/android_linker_ns.cpp" -o "$out/ns.o"
$cxx -c "$ns/elf_soname_patcher.cpp" -o "$out/soname.o"
$cxx -Wall -Wextra -c proxy.cpp -o "$out/proxy.o"
$cxx -shared -static-libstdc++ -Wl,-soname,libvulkan.so -Wl,-z,max-page-size=16384 "$out/proxy.o" "$out/driver.o" "$out/ns.o" "$out/soname.o" \
    -o "../../app/src/main/jniLibs/arm64-v8a/libporthub_vkproxy.so" -landroid -ldl -llog
"$bin/clang" --target=aarch64-linux-android26 -O2 -fPIC -shared -Wl,-z,max-page-size=16384 \
    preload.c -o "../../app/src/main/jniLibs/arm64-v8a/libporthub_vkloader.so" -ldl -llog
