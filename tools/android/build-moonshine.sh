#!/usr/bin/env bash
# Builds the speech recognizer for Voice Command for 64-bit Android phones: libmoonshine.so, and
# libonnxruntime.so, the engine it runs its model on.
#
# Moonshine's own Android package also carries text to speech (with recordings of real speakers
# compiled in), speaker diarization and text embeddings. The patch in tools/moonshine adds a
# build option that leaves all of that out, so this script builds Moonshine from its own source
# with that option on. The result is about 4 MB instead of 11 MB and recognizes speech exactly as
# the full library does.
#
# ONNX Runtime is built here too, from its own source, the same way as for the desktop
# (tools/onnxruntime). Moonshine carries a prebuilt copy, built for Android 8.0, which calls C
# library functions that Android 5.0 and 6.0 lack, and which Android 5 cannot even read: it has
# only the newer of the two tables Android uses to look up a library's functions. Android refuses
# to load such a library. This build is for Android 5.0.
#
# usage: tools/android/build-moonshine.sh [output folder [records folder]]
# Writes libmoonshine.so and libonnxruntime.so to src/android/jniLibs/arm64-v8a, where the Android
# build copies every .so into the APK, or to the folder given. Run it once per machine before the
# first Android build. The unstripped libraries, their linker maps and the build log go to
# ~/ClaudeWorkspace/InvMgr-build/moonshine/android-arm64, never beside the shipping ones, since
# everything in jniLibs is packaged. The records of what each library was linked from, which the
# license check reads, go to src/android/voice-links/arm64-v8a, or into the second folder given.
# Needs git, curl, unzip, python3, network access for the clones and the first download of ONNX
# Runtime's dependencies, the Android NDK under ~/.gluon (the Android build installs it), and cmake
# and ninja on PATH (`uv tool install cmake ninja` gives both). ONNX Runtime takes most of the time;
# ORT_JOBS sets how many compiles run at once (default: one per CPU thread).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
# The pinned commits, the patches, and the clone and download steps, shared with the desktop build.
. "$HERE/../moonshine/source.sh"
. "$HERE/../onnxruntime/source.sh"
# Made absolute, since the build changes folder before writing to them.
OUT="$(realpath -m "${1:-$HERE/../../src/android/jniLibs/arm64-v8a}")"
RECORDS="$(realpath -m "${2:-$HERE/../../src/android/voice-links}")"
BUILD_HOME="$HOME/ClaudeWorkspace/InvMgr-build"
DEBUG="$BUILD_HOME/moonshine/android-arm64"
# Android 5.0, the oldest Android the app installs on. ONNX Runtime's build reads it too.
ANDROID_API=21

NDK_ROOT="$(find "$HOME/.gluon/substrate/Android/ndk" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -1)"
if [ -z "$NDK_ROOT" ]; then
    echo "STOPPED: no Android NDK under ~/.gluon/substrate/Android/ndk. Run an Android build first." >&2
    exit 1
fi
for tool in git curl unzip python3 cmake ninja; do
    command -v "$tool" >/dev/null || { echo "STOPPED: $tool is not on PATH." >&2; exit 1; }
done

# On disk, not in /tmp, which is often a RAM disk (it is on Arch): ONNX Runtime's build tree comes
# to about 2.5 GB.
mkdir -p "$BUILD_HOME"
work="$(mktemp -d "$BUILD_HOME/moonshine-android.XXXXXX")"
trap 'rm -rf "$work"' EXIT

# Only core/ is built. The Android JNI folder comes too because core's CMake file adds it for every
# Android build, even though only the library target is built here.
moonshine_source "$work/moonshine" core language-bindings/android/moonshine-jni

mkdir -p "$OUT" "$DEBUG"
LOG="$DEBUG/build.log"
: >"$LOG"
# ONNX Runtime, limited to the operators Moonshine's models use. Moonshine's CMake links against
# whatever sits where its prebuilt copy would, so the build goes there, and the Git LFS pointer in
# its place is never fetched: nothing of the prebuilt is downloaded.
ORT_LIB="$work/moonshine/core/third-party/onnxruntime/lib/android/arm64"
OPERATORS="$work/moonshine/core/third-party/onnxruntime/moonshine-required-operators.config"
if ! { onnxruntime_source "$work/onnxruntime" \
       && onnxruntime_build "$work/onnxruntime" android "$OPERATORS" "$work/ort-android" "$ORT_LIB"; } \
       >>"$LOG" 2>&1; then
    tail -20 "$LOG" >&2
    echo "STOPPED: the ONNX Runtime build failed; the whole log is $LOG." >&2
    exit 1
fi
cd "$work/moonshine"
# Moonshine's messages name their source files, and the compiler would write each one's full path,
# which holds this run's random temporary folder. The prefix map writes "moonshine/..." instead, so
# two builds of the same source come out byte for byte the same, and the license check can prove
# what is in the library by its bytes. The linker's map names the file every part of the library
# came from, for the record written at the end; lld links the same bytes with or without it.
if ! { cmake -S core -B build -G Ninja \
           -DCMAKE_TOOLCHAIN_FILE="$NDK_ROOT/build/cmake/android.toolchain.cmake" \
           -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM="android-$ANDROID_API" \
           -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
           -DCMAKE_BUILD_TYPE=RelWithDebInfo \
           -DCMAKE_C_FLAGS="-ffile-prefix-map=$work/moonshine=moonshine" \
           -DCMAKE_CXX_FLAGS="-ffile-prefix-map=$work/moonshine=moonshine" \
           -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-Map=$DEBUG/libmoonshine.so.map" \
           -DMOONSHINE_ASR_ONLY=ON -DMOONSHINE_TTS_BUILD_ONNX=OFF \
       && cmake --build build --target moonshine; } >>"$LOG" 2>&1; then
    tail -20 "$LOG" >&2
    echo "STOPPED: the build failed; the whole log is $LOG." >&2
    exit 1
fi

# RelWithDebInfo keeps the optimizations and adds debug information; the stripped copy is what
# ships, and the unstripped one stays beside it for reading a crash's stack trace. ONNX Runtime's
# build strips its own, and keeps an unstripped copy and its map in its build folder.
"$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded \
    -o "$OUT/libmoonshine.so" build/libmoonshine.so
cp build/libmoonshine.so "$DEBUG/libmoonshine.unstripped.so"
cp "$ORT_LIB/libonnxruntime.so" "$OUT/"
cp "$work/ort-android/libonnxruntime.unstripped.so" "$work/ort-android/libonnxruntime.so.map" "$DEBUG/"
# What each shipped library was linked from, for the license check.
rm -rf "$RECORDS/arm64-v8a"
python3 "$HERE/../desktop/link-inputs.py" "$DEBUG/libmoonshine.so.map" "$work" "$RECORDS" \
    "arm64-v8a:$OUT/libmoonshine.so=libmoonshine.so@$work/moonshine/build"
python3 "$HERE/../desktop/link-inputs.py" "$DEBUG/libonnxruntime.so.map" "$work" "$RECORDS" \
    "arm64-v8a:$OUT/libonnxruntime.so=libonnxruntime.so@$work/ort-android/cmake"
echo "Built from Moonshine $MOONSHINE_TAG ($MOONSHINE_COMMIT) and ONNX Runtime $ORT_TAG ($ORT_COMMIT)" \
    "with tools/moonshine's and tools/onnxruntime's patches, for Android API $ANDROID_API, into $OUT:"
ls -l "$OUT"
