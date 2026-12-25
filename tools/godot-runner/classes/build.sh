#!/bin/sh
# NDK=<android-ndk-r27c> GODOT=<folder with gdextension_interface.h of Godot 4.2.2 (core/extension)> sh build.sh
set -e
cd "$(dirname "$0")"
CC=$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/clang* | grep -E '/clang(\.exe)?$' | head -1)
OUT=../../../app/src/main/jniLibs/arm64-v8a/libporthub_classes.so
"$CC" --target=aarch64-linux-android26 -Os -Wall -Wextra -fvisibility=hidden -shared -s -Wl,-z,max-page-size=16384 -Wl,-soname,libporthub_classes.so -I "$GODOT" classes.c -o "$OUT"
ls -l "$OUT"
