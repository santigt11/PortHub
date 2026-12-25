#!/bin/bash
# Builds Unity's Mono for 64-bit Android (arm64), which Unity itself doesn't ship. Runs on Linux; see README.md.
#   NDK=<android-ndk r27>  MONO=<Unity-Technologies/mono>  BDWGC=<Unity-Technologies/bdwgc>  COREFX=<mono/corefx>  [WORK=dir]  ./build.sh
set -e -o pipefail
: "${NDK:?set NDK to the Android NDK (r27)}"; : "${MONO:?set MONO to the mono source}"; : "${BDWGC:?set BDWGC to the bdwgc source}"; : "${COREFX:?set COREFX to the corefx source}"
WORK=${WORK:-$PWD/work}; SRC=$WORK/mono; mkdir -p "$WORK"
[ ! -e "$SRC" ] || { echo "$SRC exists: remove it for a new build"; exit 1; }
mkdir -p "$SRC/external/bdwgc"
tar cf - -C "$MONO" --exclude=.git --exclude=./mcs/class --exclude=./mcs/tests --exclude=./mcs/errors --exclude=./mcs/tools --exclude=./mcs/mcs . | tar xf - -C "$SRC"
tar cf - -C "$BDWGC" --exclude=.git . | tar xf - -C "$SRC/external/bdwgc"
mkdir -p "$SRC/external/corefx"; cp -r "$COREFX/src" "$SRC/external/corefx/"     # only src/Native is needed
cd "$SRC"
# The collector can use the compiler's atomics; Mono's configure insists on a separate library for them.
grep -q 'ac_configure_args --with-libatomic-ops=no"' configure.ac
sed -i 's/ac_configure_args --with-libatomic-ops=no"/ac_configure_args --with-libatomic-ops=none"/' configure.ac
T=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin; H=aarch64-linux-android; API=24
export CC="$T/$H$API-clang" CXX="$T/$H$API-clang++" CPP="$T/$H$API-clang -E" CXXCPP="$T/$H$API-clang++ -E"
export LD=$T/ld.lld AR=$T/llvm-ar RANLIB=$T/llvm-ranlib STRIP=$T/llvm-strip NM=$T/llvm-nm
# Settings follow external/buildscripts/build.pl (--androidarch=aarch64); the last line is for a newer clang.
export CFLAGS="-DGC_BUILTIN_ATOMIC -DANDROID -DPLATFORM_ANDROID -DLINUX -D__linux__ -DHAVE_USR_INCLUDE_MALLOC_H -D_POSIX_PATH_MAX=256 \
-DS_IWRITE=S_IWUSR -DHAVE_PTHREAD_MUTEX_TIMEDLOCK -fpic -g -O2 -ffunction-sections -fdata-sections -fno-strict-aliasing \
-Wno-implicit-function-declaration -Wno-int-conversion -Wno-incompatible-function-pointer-types -Wno-incompatible-pointer-types"
export CXXFLAGS="$CFLAGS" CPPFLAGS="$CFLAGS" LDFLAGS="-Wl,--gc-sections -ldl -lm -llog -lc -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1"
./autogen.sh --host=$H --prefix="$WORK/out" --disable-mcs-build --with-glib=embedded --disable-nls --with-mcs-docs=no \
  --enable-no-threads-discovery=yes --enable-ignore-dynamic-loading=yes --enable-dont-register-main-static-data=yes \
  --enable-thread-local-alloc=no --enable-unity-define=yes --with-unityjit=yes --with-unityaot=yes --with-monotouch=no \
  --disable-parallel-mark --disable-shared-handles --with-sigaltstack=no --with-tls=pthread --disable-visibility-hidden \
  mono_cv_uscore=yes --disable-btls --with-sgen=no
for d in external/bdwgc mono/culture mono/eglib mono/arch mono/zlib mono/utils mono/cil mono/metadata mono/mini mono/native; do
  make -j"${JOBS:-$(nproc)}" -C $d V=0
done
cp mono/mini/.libs/libmonoboehm-2.0.so "$WORK/libmono64.debug.so"
"$STRIP" -o "$WORK/libmono64.so" "$WORK/libmono64.debug.so"
"$STRIP" -o "$WORK/libmono-native.so" mono/native/.libs/libmono-native.so
make -C support V=0 libMonoPosixHelper.la
"$STRIP" -o "$WORK/libMonoPosixHelper.so" support/.libs/libMonoPosixHelper.so
ls -la "$WORK"/*.so
