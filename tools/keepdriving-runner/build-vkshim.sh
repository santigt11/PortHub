#!/bin/sh
# Builds the Keep Driving runner's custom libvulkan.so (AdrenoTools + generated
# forwarding stubs). Run after libkdprobe.so has been linked.
#   ANDROID_NDK=<ndk> ADRENOTOOLS=<libadrenotools checkout> ./build-vkshim.sh
set -e
cd "$(dirname "$0")"
: "${ANDROID_NDK:?set ANDROID_NDK}"; : "${ADRENOTOOLS:?set ADRENOTOOLS}"
bin=$(ls -d "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin | head -1)
at=$ADRENOTOOLS; ns=$at/lib/linkernsbypass
out=build/probe
[ -f "$out/libkdprobe.so" ] || { echo "build libkdprobe.so first"; exit 1; }
python3 gen-vkshim.py "$bin/llvm-nm" "$out/libkdprobe.so" "$out/vkshim_syms.c" "$out/vkshim_slots.S"
cxx="$bin/clang++ --target=aarch64-linux-android26 -std=c++20 -O2 -fPIC -fvisibility=hidden -I$at/include -I$at -I$ns -I$ANDROID_NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include"
$cxx -c "$at/src/driver.cpp" -o "$out/at_driver.o"
$cxx -c "$ns/android_linker_ns.cpp" -o "$out/at_ns.o"
$cxx -c "$ns/elf_soname_patcher.cpp" -o "$out/at_soname.o"
$cxx -c vkshim.cpp -o "$out/vkshim.o"
cc="$bin/clang --target=aarch64-linux-android26 -O2 -fPIC"
$cc -c "$out/vkshim_syms.c" -o "$out/vkshim_syms.o"
$cc -c "$out/vkshim_slots.S" -o "$out/vkshim_slots.o"
$cxx -shared -static-libstdc++ -Wl,-soname,libvulkan.so -Wl,-z,max-page-size=16384 \
    "$out/vkshim.o" "$out/vkshim_syms.o" "$out/vkshim_slots.o" \
    "$out/at_driver.o" "$out/at_ns.o" "$out/at_soname.o" \
    -o "$out/libvulkan.so" -landroid -ldl -llog
echo "built $out/libvulkan.so"
