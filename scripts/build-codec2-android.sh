#!/usr/bin/env bash
# Builds Codec 2 (static) for Android and wraps it in libcodec2jni.so for each ABI.
# Output: app/src/main/jniLibs/<abi>/libcodec2jni.so, which Gradle packages into the APK automatically.
# Expects the Codec 2 source in third_party/codec2 (the workflow clones it).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
C2="$ROOT/third_party/codec2"
JNI_SRC="$ROOT/app/src/main/cpp/codec2_jni.c"
JOBS="$(nproc)"

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
  SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
  NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -n1 || true)"
fi
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
  echo "No Android NDK found"
  exit 1
fi
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"

echo "== NDK: $NDK"
echo "== Codec 2 commit: $(git -C "$C2" log -1 --oneline 2>/dev/null || echo unknown)"
echo "== cmake: $(cmake --version | head -n1)"

# 1. Native (host) build. Codec 2 generates its codebook tables with helper programs that must run
#    on the build machine, so the Android build imports them from here.
echo "== Host build"
cmake -S "$C2" -B "$ROOT/build/codec2-host" -DCMAKE_BUILD_TYPE=Release -DUNITTEST=OFF
cmake --build "$ROOT/build/codec2-host" -j"$JOBS"

IMPORT="$(find "$ROOT/build/codec2-host" -name ImportExecutables.cmake | head -n1 || true)"
if [ -z "$IMPORT" ]; then
  echo "ImportExecutables.cmake was not produced by the host build. Build directory contents:"
  find "$ROOT/build/codec2-host" -maxdepth 2 | head -n 100
  exit 1
fi
echo "== Using $IMPORT"

# 2. Cross build for one ABI, then wrap the static library in the JNI bridge.
build_abi() {
  local abi="$1" triple="$2"
  local b="$ROOT/build/codec2-$abi"
  local out="$ROOT/app/src/main/jniLibs/$abi"

  echo "== Codec 2 for $abi"
  cmake -S "$C2" -B "$b" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" \
    -DANDROID_PLATFORM=android-21 \
    -DCMAKE_BUILD_TYPE=Release \
    -DUNITTEST=OFF \
    -DBUILD_SHARED_LIBS=OFF \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DIMPORT_EXECUTABLES="$IMPORT"
  cmake --build "$b" --target codec2 -j"$JOBS"

  local lib
  lib="$(find "$b" -name 'libcodec2.a' | head -n1 || true)"
  if [ -z "$lib" ]; then
    echo "libcodec2.a not found for $abi. Library files in the build tree:"
    find "$b" -name 'libcodec2*'
    exit 1
  fi

  # Codec 2 generates a version.h at configure time; add every directory that holds one.
  local incs="-I$C2/src -I$b -I$b/src"
  while IFS= read -r d; do
    incs="$incs -I$d"
  done < <(find "$b" -name version.h -printf '%h\n' | sort -u)

  mkdir -p "$out"
  # shellcheck disable=SC2086
  "$TOOLCHAIN/bin/${triple}-clang" -shared -fPIC -O2 $incs \
    -o "$out/libcodec2jni.so" "$JNI_SRC" "$lib" -lm \
    -Wl,-z,max-page-size=16384

  echo "== JNI symbols exported by $abi build:"
  "$TOOLCHAIN/bin/llvm-nm" -D --defined-only "$out/libcodec2jni.so" | grep Codec2Native
  ls -l "$out/libcodec2jni.so"
}

build_abi arm64-v8a aarch64-linux-android21
build_abi armeabi-v7a armv7a-linux-androideabi21

echo "== Done"
