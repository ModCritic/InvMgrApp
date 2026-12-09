#!/usr/bin/env bash
# Builds Voice Command's speech recognizer for the desktop jar: Moonshine and a small bridge
# library, for 64-bit Linux and 64-bit Windows, both from this Linux machine.
#
# usage: tools/desktop/build-voice.sh [output folder]
# Writes linux-x64/ and windows-x64/ into src/desktop/voice, or the folder given, each with
# Moonshine's library, the ONNX Runtime it runs on (built here from ONNX Runtime's source with
# tools/onnxruntime's patch, so the Windows one needs no Microsoft C++ runtime and carries no
# telemetry), the bridge from desktop-native/ and native/invmgr_moonshine.c, and files.txt, which
# names every file with its SHA-256 and size. Beside that folder it writes <folder>-links, which
# names every file the linker put into each library (tools/desktop/link-inputs.py), for the license
# check; it is not shipped. The desktop-jar build puts the first folder in the jar, beside the
# model from tools/android/fetch-voice-model.sh. Run it once per machine before the first
# desktop jar. The build log goes to ~/ClaudeWorkspace/InvMgr-build/moonshine/desktop.
#
# The compiler is Zig, downloaded once to ~/ClaudeWorkspace/InvMgr-build/zig and checked against
# the hash below. It builds for any target from here, and for Linux it builds against glibc 2.28,
# so the result loads on distributions back to 2018 and not only on this machine's (a build with
# this machine's own compiler needed glibc 2.43, read from the library on 2026-11-11). It also
# carries its own C++ library and links it into what it builds, so nothing needs the system's.
#
# Needs git, curl, unzip, python3, cmake and ninja (`uv tool install cmake ninja`), network access
# for the downloads, and the two Temurin JDKs the installer build uses, for their JNI headers.
# ONNX Runtime takes most of the time; ORT_JOBS sets how many compiles run at once (default: one
# per CPU thread).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
. "$REPO/tools/moonshine/source.sh"
. "$REPO/tools/onnxruntime/source.sh"
OUT="${1:-$REPO/src/desktop/voice}"
BUILD_HOME="$HOME/ClaudeWorkspace/InvMgr-build"
DEBUG="$BUILD_HOME/moonshine/desktop"

# Zig 0.17.0, released 2026-10-01. The SHA-256 is the one ziglang.org/download/index.json listed for
# this file on 2026-11-11; a download that differs is refused.
ZIG_VERSION="0.17.0"
ZIG_FILE="zig-x86_64-linux-$ZIG_VERSION.tar.xz"
ZIG_SHA256="1cbe9df9f27e6b78d14ccbca43b6703a404ef79ef1c463de901d7f088d4e2026"
ZIG="$BUILD_HOME/zig/zig-x86_64-linux-$ZIG_VERSION/zig"

# JNI headers. jni.h is the same everywhere; jni_md.h differs, and Windows' says a C long is 32 bits.
LINUX_JDK="$BUILD_HOME/temurin/jdk-17.0.21+9"
WINDOWS_JDK="$BUILD_HOME/windows/jdk-17.0.21+9"

for tool in git curl unzip python3 cmake ninja; do
    command -v "$tool" >/dev/null || { echo "STOPPED: $tool is not on PATH." >&2; exit 1; }
done
for header in "$LINUX_JDK/include/linux/jni_md.h" "$WINDOWS_JDK/include/win32/jni_md.h"; do
    [ -f "$header" ] || { echo "STOPPED: no $header. The installer build's JDKs are needed." >&2; exit 1; }
done

# On disk, not in /tmp: ONNX Runtime's two build trees come to about 5 GB, and /tmp is often a RAM
# disk (it is on Arch), where that much would crowd out memory the build itself needs.
mkdir -p "$BUILD_HOME"
work="$(mktemp -d "$BUILD_HOME/voice-build.XXXXXX")"
trap 'rm -rf "$work"' EXIT

if [ ! -x "$ZIG" ]; then
    curl -fsSL -o "$work/$ZIG_FILE" "https://ziglang.org/download/$ZIG_VERSION/$ZIG_FILE"
    got="$(sha256sum "$work/$ZIG_FILE" | cut -d' ' -f1)"
    if [ "$got" != "$ZIG_SHA256" ]; then
        echo "STOPPED: the Zig download has SHA-256 $got, not $ZIG_SHA256." >&2
        exit 1
    fi
    mkdir -p "$BUILD_HOME/zig"
    tar -xJf "$work/$ZIG_FILE" -C "$BUILD_HOME/zig"
fi

mkdir -p "$DEBUG"
LOG="$DEBUG/build.log"
: >"$LOG"
# Zig prints every link it runs into the log, cached or not, which is how the records of what each
# library is made of are written at the end.
export ZIG_VERBOSE_LINK=1

moonshine_source "$work/moonshine" core

# Two license texts the app's Licenses page needs that no source this build fetches carries:
# Silero's, whose voice-activity model Moonshine compiles in, and winpthreads', which MinGW-w64
# links into ONNX Runtime on Windows (only its upstream COPYING has the Lockless Inc. notice).
# Pinned by commit and SHA-256, read 2026-11-12; kept beside ONNX Runtime's in $VOICE_SOURCES.
fetch_text() {
    local url="$1" want="$2" dest="$VOICE_SOURCES/$3"
    if [ ! -f "$dest" ] || [ "$(sha256sum "$dest" | cut -d' ' -f1)" != "$want" ]; then
        mkdir -p "$VOICE_SOURCES" && curl -fsSL -o "$dest" "$url"
    fi
    if [ "$(sha256sum "$dest" | cut -d' ' -f1)" != "$want" ]; then
        echo "STOPPED: $url does not have SHA-256 $want." >&2
        exit 1
    fi
}
fetch_text https://raw.githubusercontent.com/snakers4/silero-vad/b163605b3f44c3aadf28f97b125a2f7c461e9a7f/LICENSE \
    2e63e9a38b6e8fc0c7bc37ce174caca1862870856c6daf5697cfb785e925520b silero-vad-LICENSE
fetch_text https://raw.githubusercontent.com/mingw-w64/mingw-w64/a215715f0b87c06f8eb11d3b499bfef66de47179/mingw-w64-libraries/winpthreads/COPYING \
    63263614cdd29f2f93cba85e992f041b31f9fc7b4033692f31269489a8a1b177 winpthreads-COPYING
# ONNX Runtime for both systems, limited to the operators Moonshine's models use. Moonshine's
# CMake links whatever sits where its prebuilt copies would, so the builds go there. Their Git LFS
# pointers are never fetched: nothing of Microsoft's prebuilt ONNX Runtime is downloaded.
ORT_DIR=core/third-party/onnxruntime/lib
OPERATORS="$work/moonshine/core/third-party/onnxruntime/moonshine-required-operators.config"
if ! { onnxruntime_source "$work/onnxruntime" \
       && onnxruntime_build "$work/onnxruntime" linux "$OPERATORS" "$work/ort-linux" \
              "$work/moonshine/$ORT_DIR/linux/x86_64" \
       && onnxruntime_build "$work/onnxruntime" windows "$OPERATORS" "$work/ort-windows" \
              "$work/moonshine/$ORT_DIR/windows/x86_64"; } >>"$LOG" 2>&1; then
    tail -20 "$LOG" >&2
    echo "STOPPED: the ONNX Runtime build failed; the whole log is $LOG." >&2
    exit 1
fi
cd "$work/moonshine"

# CMake wants each compiler as one program, so each target gets small scripts that call Zig with
# that target. The prefix maps write "moonshine/..." and "invmgr/..." in place of this run's
# temporary folder and this checkout's path, so two builds come out byte for byte the same.
PREFIXES="-ffile-prefix-map=$work/moonshine=moonshine -ffile-prefix-map=$REPO=invmgr"
tools() {
    local name="$1" target="$2"
    for pair in "cc:cc" "cxx:c++"; do
        printf '#!/bin/sh\nexec "%s" %s -target %s "$@"\n' "$ZIG" "${pair#*:}" "$target" \
            >"$work/$name-${pair%%:*}"
    done
    printf '#!/bin/sh\nexec "%s" ar "$@"\n' "$ZIG" >"$work/$name-ar"
    printf '#!/bin/sh\nexec "%s" ranlib "$@"\n' "$ZIG" >"$work/$name-ranlib"
    printf '#!/bin/sh\nexec "%s" rc "$@"\n' "$ZIG" >"$work/$name-rc"
    chmod +x "$work/$name"-*
    cat >"$work/$name.cmake" <<EOF
set(CMAKE_SYSTEM_NAME $3)
set(CMAKE_SYSTEM_PROCESSOR x86_64)
set(CMAKE_C_COMPILER "$work/$name-cc")
set(CMAKE_CXX_COMPILER "$work/$name-cxx")
set(CMAKE_AR "$work/$name-ar")
set(CMAKE_RANLIB "$work/$name-ranlib")
set(CMAKE_RC_COMPILER "$work/$name-rc")
EOF
}
tools linux x86_64-linux-gnu.2.28 Linux
tools windows x86_64-windows-gnu Windows

# Builds Moonshine for one target into build-<name>. -s strips what ships of its debugging
# information.
build_moonshine() {
    local name="$1"
    if ! { cmake -S core -B "build-$name" -G Ninja \
               -DCMAKE_TOOLCHAIN_FILE="$work/$name.cmake" \
               -DCMAKE_BUILD_TYPE=Release \
               -DCMAKE_C_FLAGS="$PREFIXES" -DCMAKE_CXX_FLAGS="$PREFIXES" \
               -DCMAKE_SHARED_LINKER_FLAGS="-s" \
               -DMOONSHINE_ASR_ONLY=ON -DMOONSHINE_TTS_BUILD_ONNX=OFF -DMOONSHINE_BUILD_SHARED=ON \
           && cmake --build "build-$name" --target moonshine; } >>"$LOG" 2>&1; then
        tail -20 "$LOG" >&2
        echo "STOPPED: the $name build failed; the whole log is $LOG." >&2
        exit 1
    fi
}
build_moonshine linux
build_moonshine windows

BRIDGE_SOURCES=("$REPO/desktop-native/invmgr_voice.c" "$REPO/native/invmgr_moonshine.c")
# The bridge opens Moonshine itself, so it links against nothing of Moonshine's. On glibc 2.28,
# dlopen still lives in libdl.
"$work/linux-cc" -shared -fPIC -O2 -s $PREFIXES -o libinvmgr_voice.so "${BRIDGE_SOURCES[@]}" \
    -I "$REPO/native" -I "$LINUX_JDK/include" -I "$LINUX_JDK/include/linux" -ldl >>"$LOG" 2>&1
"$work/windows-cc" -shared -O2 -s $PREFIXES -o invmgr_voice.dll "${BRIDGE_SOURCES[@]}" \
    -I "$REPO/native" -I "$WINDOWS_JDK/include" -I "$WINDOWS_JDK/include/win32" >>"$LOG" 2>&1

# Writes one target's files and their list. The bridge comes first in files.txt, which is the
# order the app loads them in; Moonshine finds ONNX Runtime by itself.
ship() {
    local folder="$OUT/$1"
    shift
    rm -rf "$folder"
    mkdir -p "$folder"
    cp "$@" "$folder/"
    (cd "$folder" && for file in "$@"; do
        name="$(basename "$file")"
        echo "$name $(sha256sum "$name" | cut -d' ' -f1) $(stat -c %s "$name")"
    done) >"$folder/files.txt"
}
ship linux-x64 libinvmgr_voice.so build-linux/libmoonshine.so "$ORT_DIR/linux/x86_64/libonnxruntime.so.1"
ship windows-x64 invmgr_voice.dll build-windows/libmoonshine.dll "$ORT_DIR/windows/x86_64/onnxruntime.dll"

# What each shipped library was linked from, for the license check. The bridges link in this
# folder; Moonshine and ONNX Runtime in their CMake build folders.
RECORDS="$OUT-links"
rm -rf "$RECORDS"
python3 "$HERE/link-inputs.py" "$LOG" "$work" "$RECORDS" \
    "linux-x64:$OUT/linux-x64/libinvmgr_voice.so=libinvmgr_voice.so@$work/moonshine" \
    "linux-x64:$OUT/linux-x64/libmoonshine.so=libmoonshine.so@$work/moonshine/build-linux" \
    "linux-x64:$OUT/linux-x64/libonnxruntime.so.1=libonnxruntime.so.1.23.2@$work/ort-linux/cmake" \
    "windows-x64:$OUT/windows-x64/invmgr_voice.dll=invmgr_voice.dll@$work/moonshine" \
    "windows-x64:$OUT/windows-x64/libmoonshine.dll=libmoonshine.dll@$work/moonshine/build-windows" \
    "windows-x64:$OUT/windows-x64/onnxruntime.dll=onnxruntime.dll@$work/ort-windows/cmake"

echo "Built from Moonshine $MOONSHINE_TAG ($MOONSHINE_COMMIT) with tools/moonshine's patch and Zig $ZIG_VERSION, into $OUT:"
cat "$OUT/linux-x64/files.txt" "$OUT/windows-x64/files.txt"
