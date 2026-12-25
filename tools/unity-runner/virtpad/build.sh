#!/bin/sh
# Builds libporthub_virtpad.so (the native getters onto dev.porthub.touch.VirtualXboxPad) into PortHub's jniLibs.
#   NDK=<android-ndk-r27c> ./build.sh
set -e
cd "$(dirname "$0")"
: "${NDK:?set NDK to the Android NDK (r27c)}"
BIN=$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin | cut -d' ' -f1)
OUT=../../../app/src/main/jniLibs/arm64-v8a
mkdir -p "$OUT"
"$BIN/clang" --target=aarch64-linux-android26 -O2 -fPIC -shared virtpad.c -o "$OUT/libporthub_virtpad.so"
"$BIN/llvm-nm" -D --defined-only "$OUT/libporthub_virtpad.so" | grep -q ' porthub_pad_buttons$'
ls -lh "$OUT/libporthub_virtpad.so"
