#!/bin/bash
# Builds libil2cpp.so for the 2017 Mono64 games (Blasphemous): the same bridge.c as build-bridge.sh, linked
# against Unity 2017.4's Mono (libmonobdwgc-2.0.so, shipped in PortHub's jniLibs) instead of the 2021 runtime.
# Functions that runtime lacks become zero-returning stubs (gen.py --optional); bridge.c guards the rest.
#   NDK_BIN=<ndk>/toolchains/llvm/prebuilt/<host>/bin  MONO_LIB=<libmonobdwgc-2.0.so>  [OUT=out-2017]  ./build-bridge-2017.sh
set -e; cd "$(dirname "$0")"
: "${NDK_BIN:?set NDK_BIN}"; : "${MONO_LIB:?set MONO_LIB to the 2017 runtime (libmonobdwgc-2.0.so)}"; OUT=${OUT:-out-2017}; mkdir -p "$OUT"
cp "$MONO_LIB" "$OUT/libmonobdwgc-2.0.so"     # its soname
"$NDK_BIN/llvm-nm" -D --defined-only "$OUT/libmonobdwgc-2.0.so" | awk '{print $3}' | tr -d '\r' | sort -u > "$OUT/exports.txt"
python3 gen.py api.txt "$OUT/exports.txt" src/bridge.c "$OUT/forward.S" --optional
"$NDK_BIN/clang" --target=aarch64-linux-android26 -O2 -g -Wall -fPIC -shared -fvisibility=hidden -Wl,-soname,libil2cpp.so \
  -Wl,-z,max-page-size=16384 src/bridge.c "$OUT/forward.S" "$OUT/libmonobdwgc-2.0.so" -llog -ldl -o "$OUT/libil2cpp.so"
"$NDK_BIN/llvm-strip" "$OUT/libil2cpp.so"
echo "wrote $OUT/libil2cpp.so (ship it as libporthub_mono64_2017.so)"
