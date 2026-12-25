#!/bin/bash
# Builds libil2cpp.so, the layer between Unity's 64-bit player and Mono. After build.sh.
#   NDK_BIN=<ndk>/toolchains/llvm/prebuilt/<host>/bin  MONO_LIB=<libmono64.so>  [OUT=out]  ./build-bridge.sh
set -e; cd "$(dirname "$0")"
: "${NDK_BIN:?set NDK_BIN}"; : "${MONO_LIB:?set MONO_LIB to libmono64.so}"; OUT=${OUT:-out}; mkdir -p "$OUT"
cp "$MONO_LIB" "$OUT/libmonoboehm-2.0.so"     # its soname
"$NDK_BIN/llvm-nm" -D --defined-only "$OUT/libmonoboehm-2.0.so" | awk '{print $3}' | tr -d '\r' | sort -u > "$OUT/exports.txt"
python gen.py api.txt "$OUT/exports.txt" src/bridge.c "$OUT/forward.S"
"$NDK_BIN/clang" --target=aarch64-linux-android24 -O2 -g -Wall -fPIC -shared -fvisibility=hidden -Wl,-soname,libil2cpp.so -Wl,--no-undefined \
  -Wl,-z,max-page-size=16384 src/bridge.c "$OUT/forward.S" "$OUT/libmonoboehm-2.0.so" -llog -ldl -o "$OUT/libil2cpp.so"
