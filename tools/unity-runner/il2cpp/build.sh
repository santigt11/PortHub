#!/bin/sh
# Builds PortHub's IL2CPP loader: libil2cpp.so (bridge + Box64 + PE loader + Win32 shim) for Unity's arm64 Android
# IL2CPP player, and stub-x64, the placeholder program Box64's initialisation wants.
#   NDK=<android-ndk-r27c>  BOX64=<box64-0.4.4 source>  [UNITY_API="api-2020.3.txt api-2023.2.txt"]  ./build.sh
# Box64 is built from its unmodified v0.4.4 release first (see README.md for the options).
set -e
cd "$(dirname "$0")"
: "${NDK:?set NDK to the Android NDK (r27c)}"; : "${BOX64:?set BOX64 to the Box64 0.4.4 source}"
case "$(uname -s)" in MINGW*|MSYS*) HOST=windows-x86_64; EXE=.exe;; Darwin) HOST=darwin-x86_64; EXE=;; *) HOST=linux-x86_64; EXE=;; esac
BIN=$NDK/toolchains/llvm/prebuilt/$HOST/bin
CC="$BIN/clang$EXE"; TGT="--target=aarch64-linux-android30"
BLD=${BOX64_BUILD:-$BOX64/build-a64}
OUT=out; mkdir -p $OUT
if [ ! -f "$BLD/libdynarec.a" ]; then
  cmake -S "$BOX64" -B "$BLD" -G Ninja -DCMAKE_BUILD_TYPE=RelWithDebInfo -DANDROID=1 -DARM_DYNAREC=ON \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-30
  cmake --build "$BLD"
fi
python3 gen.py ${UNITY_API:-api-2020.3.txt api-2023.2.txt} 2>/dev/null || python gen.py ${UNITY_API:-api-2020.3.txt api-2023.2.txt}
INC="-I$BOX64/src/include -I$BOX64/src -I$BOX64/src/wrapped/generated"
DEF="-DANDROID -DARM64 -DCONFIG_64BIT -DDYNAREC"
CF="$TGT -O2 -g -fPIC -fvisibility=hidden"
"$CC" $TGT $DEF $INC -O1 -g -fPIC -fvisibility=hidden -std=gnu11 -c src/embed.c -o $OUT/embed.o
for f in peload shim_core shim_misc shim_extra seh bridge plugins; do "$CC" $CF -Wno-unused-parameter -Isrc -c src/$f.c -o $OUT/$f.o; done
"$CC" $TGT -c src/ncall.S -o $OUT/ncall.o
find "$BLD/CMakeFiles/mainobj.dir" "$BLD/CMakeFiles/interpreter.dir" -name "*.o" ! -name "main.c.o" > $OUT/objs.txt
case "$HOST" in windows*) while read o; do cygpath -m "$o"; done < $OUT/objs.txt > $OUT/objs.rsp;; *) cp $OUT/objs.txt $OUT/objs.rsp;; esac
"$CC" $TGT -shared -fuse-ld=lld -Wl,--build-id=sha1 -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-soname,libil2cpp.so -o $OUT/libil2cpp.debug.so \
  $OUT/bridge.o $OUT/plugins.o $OUT/ncall.o $OUT/embed.o $OUT/peload.o $OUT/shim_core.o $OUT/shim_misc.o $OUT/shim_extra.o $OUT/seh.o @$OUT/objs.rsp "$BLD/libdynarec.a" -lm -ldl -llog
"$BIN/llvm-strip$EXE" -o $OUT/libil2cpp.so $OUT/libil2cpp.debug.so
"$CC" --target=x86_64-linux-gnu -O2 -nostdlib -static -fuse-ld=lld -Wl,-e,_start src/stub.c -o $OUT/stub-x64
echo "il2cpp exports: $("$BIN/llvm-nm$EXE" -D --defined-only $OUT/libil2cpp.so | grep -c ' il2cpp_')"
ls -la $OUT/libil2cpp.so $OUT/stub-x64
