#!/bin/sh
# Builds the probe into the app's native libraries, and the two small libraries AdrenoTools needs beside it. Needs the
# NDK, and AdrenoTools (BSD-2-Clause) at commit 8fae8ce254dfc1344527e05301e43f37dea2df80 with its submodule:
#   git clone --recursive https://github.com/bylaws/libadrenotools
#   ANDROID_NDK=<path> ADRENOTOOLS=<checkout> ./build.sh
# The probe is an executable, named like a library because that's the only place Android lets an app run programs from.
set -e
cd "$(dirname "$0")"
: "${ANDROID_NDK:?set ANDROID_NDK to the Android NDK}"; : "${ADRENOTOOLS:?set ADRENOTOOLS to a libadrenotools checkout}"
bin=$(ls -d "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin)
jni=../../app/src/main/jniLibs
at=$ADRENOTOOLS; ns=$at/lib/linkernsbypass
out=${BUILD:-out}; mkdir -p "$out"
flags="-O2 -s -Wall -Wextra -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1"

# AdrenoTools: the loader, linked into the probe and the macOS runner, and its hooks, which must be files of their own.
cxx="$bin/clang++ --target=aarch64-linux-android26 -std=c++20 -O2 -fPIC -fvisibility=hidden -I$at/include -I$at -I$ns"
$cxx -c "$at/src/driver.cpp" -o "$out/driver.o"
$cxx -c "$ns/android_linker_ns.cpp" -o "$out/ns.o"
$cxx -c "$ns/elf_soname_patcher.cpp" -o "$out/soname.o"
rm -f "$out/libadrenotools.a"; "$bin/llvm-ar" rcs "$out/libadrenotools.a" "$out/driver.o" "$out/ns.o" "$out/soname.o"
$cxx $flags -shared -static-libstdc++ -Wl,-soname,libhook_impl.so "$at/src/hook/hook_impl.cpp" "$out/ns.o" "$out/soname.o" \
    -o "$jni/arm64-v8a/libhook_impl.so" -landroid -ldl -llog
"$bin/clang" --target=aarch64-linux-android26 $flags -shared -fPIC -fvisibility=hidden -Wl,-soname,libmain_hook.so -Wl,-z,global \
    -x c "$at/src/hook/main_hook.c" -x none "$jni/arm64-v8a/libhook_impl.so" -o "$jni/arm64-v8a/libmain_hook.so"

"$bin/clang" --target=aarch64-linux-android26 -O2 -fPIE -Wall -Wextra -I"$at/include" -c probe.c -o "$out/probe.o"
"$bin/clang++" --target=aarch64-linux-android26 $flags -pie -static-libstdc++ "$out/probe.o" "$out/libadrenotools.a" \
    -o "$jni/arm64-v8a/libgpuprobe.so" -lEGL -lGLESv3 -landroid -llog -ldl
"$bin/clang" --target=x86_64-linux-android26 $flags -fPIE -pie probe.c -o "$jni/x86_64/libgpuprobe.so" -lEGL -lGLESv3 -ldl
