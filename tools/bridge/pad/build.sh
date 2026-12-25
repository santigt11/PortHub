#!/bin/sh
# Builds libporthub_pad.so for both kinds of game app into PortHub's assets. Needs ANDROID_NDK_HOME.
set -e
cd "$(dirname "$0")"
bin=$(ls -d "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin | head -1)
for t in arm64-v8a:aarch64-linux-android26 armeabi-v7a:armv7a-linux-androideabi26; do
    out=../../../app/src/main/assets/unity/pad/${t%%:*}
    mkdir -p "$out"
    "$bin/clang" --target=${t#*:} -shared -fPIC -Os -Wall -Wextra -Wl,-z,max-page-size=16384 -Wl,--build-id=none -s -o "$out/libporthub_pad.so" pad.c
done
