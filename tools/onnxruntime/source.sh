# Gets and builds ONNX Runtime, the engine Voice Command's speech recognizer (Moonshine) runs its
# model on, for the desktop and the phone. Sourced, not run, by tools/desktop/build-voice.sh and
# tools/android/build-moonshine.sh.
#
# onnxruntime_source <folder>   clones ONNX Runtime at the pinned commit into <folder>, with only
#                               the paths the build reads, puts the dependency archives the build
#                               uses into the clone's mirror/ folder, each checked against the
#                               SHA-256 below, and applies the patch beside this file. The archives,
#                               and ONNX Runtime's LICENSE and ThirdPartyNotices.txt, are also kept
#                               in $VOICE_SOURCES, where the app's Licenses page takes its texts from
#                               (tools/licenses/notices.toml), so a second build downloads nothing
# onnxruntime_build <source> <linux|windows|android> <operator list> <build folder> <output folder>
#                               builds the shared library for one system into <output folder>:
#                               libonnxruntime.so.1 for Linux, onnxruntime.dll and its import
#                               library onnxruntime.lib for Windows, both with the Zig that $ZIG
#                               names; libonnxruntime.so for 64-bit Android phones, with the Android
#                               NDK that $NDK_ROOT names, for the Android API level $ANDROID_API
#                               names, stripped, beside an unstripped copy and the linker's map
#                               (libonnxruntime.so.map) in the build folder
#
# The build is ONNX Runtime's "minimal" one, which runs only models in its own .ort format, cut down
# to the operators in the list Moonshine keeps for its models
# (core/third-party/onnxruntime/moonshine-required-operators.config in Moonshine's source). Moonshine
# builds its Android library the same way (its scripts/build-ort-android.sh), but for Android 8.0;
# the phone build here is for Android 5.0, the oldest Android the app installs on, since a library
# built for a newer Android calls C library functions an older one lacks, and Android then refuses
# to load it. The patch is what lets Zig's clang build it, and on Windows it is what keeps
# Microsoft's C++ runtime out; its own description lists every change. On Android it changes one
# line that is compiled, a model file opened through std::filesystem::path, which opens the same
# file; the rest sits behind checks for Windows, Microsoft's compiler, MinGW or x86.
#
# Both functions return 1 at the first step that fails. Every step says so itself, because a
# caller testing them with `if` turns off `set -e` inside them.

# Where the source is cloned from. Another copy of the repository can stand in, such as a clone on
# this machine: the commit check below still refuses any code but the pinned commit's. GitHub
# answered 404 for this address on 2026-11-21, when the phone build was first made from a clone here.
ORT_UPSTREAM="${ORT_UPSTREAM:-https://github.com/microsoft/onnxruntime.git}"
# ⚠ Before moving to a newer version, look for telemetry again. This one has none that can run:
# its CMake option onnxruntime_USE_TELEMETRY defaults to OFF and is set OFF below, its telemetry on
# Linux and Android is an empty class, the patch leaves the Windows one out, and no built library
# names a collector host or imports a network function (checked 2026-11-27). Newer releases were
# reported on 2026-11-27 to contact mobile.events.data.microsoft.com on load, with a device ID, unless
# ORT_DISABLE_TELEMETRY=1 is set before the library loads; search the new source and the built
# libraries for that host before trusting a new tag.
ORT_TAG="v1.23.2"
# The commit ORT_TAG led to on 2026-11-11, read with `git ls-remote`. A tag can be moved; a commit
# hash cannot.
ORT_COMMIT="a83fc4d58cb48eb68890dd689f94f28288cf2278"
ORT_PATCH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/0001-build-with-zig-for-linux-and-windows.patch"
VOICE_SOURCES="${VOICE_SOURCES:-$HOME/ClaudeWorkspace/InvMgr-build/voice-sources}"

# The dependency archives this build uses, by their names in ONNX Runtime's cmake/deps.txt, which
# gives each one's download address and a SHA-1. SHA-1 is no longer safe against a deliberately
# forged file, so each archive must also match the SHA-256 here, worked out on 2026-11-11 from
# copies that matched deps.txt. protoc_linux_x64 is protobuf's own compiler, which the build runs
# on this machine to turn ONNX's message definitions into C++. kleidiai, Arm's matrix kernels, is
# used only by the phone build, the one for a 64-bit ARM processor; its SHA-256 was worked out on
# 2026-11-21 from the copy the license check had read, which matched deps.txt.
ORT_DEPS=(
    "abseil_cpp 520551a68a57f58be691151d59918a7ddcd8d727f81c0bb530bca272f985e674"
    "date f4300b96f7a304d4ef9bf6e0fa3ded72159f7f2d0f605bdde3e030a0dba7cf9f"
    "eigen 6a60d76351f97132669daeeb721d6bf14b008101883ad2d687a3201c5c461eb0"
    "flatbuffers 57bd580c0772fd1a726c34ab8bf05325293bc5f9c165060a898afa1feeeb95e1"
    "microsoft_gsl eb91fcb10a6aa5ccb1d224e07a56c8ecffe9a1bb601fa1848276ec46a2200bfb"
    "microsoft_wil f116af6cd96b8404d5e3cd6ef18853f7baa9c7d96930e741591fea8b5a3ef919"
    "mp11 81431bdc44c439a324e02c07ed067f8f556419fd86f2d8b486ff568df6aac899"
    "json 04022b05d806eb5ff73023c280b68697d12b93e1b7267a0b22a1a39ec7578069"
    "kleidiai 3c025a3049efc18c3214656fc5ee5e4ddb63408193cb6bf4ec9548795ac3d153"
    "onnx 23b6f113b05ac7aa7fac0128df69aca2eabd8c8f92d2ebe39fa741a47addec6f"
    "protobuf 6a31b662deaeb0ac35e6287bda2f3369b19836e6c9f8828d4da444346f420298"
    "protoc_linux_x64 3a4c1e5f2516c639d3079b1586e703fc7bcfa2136d58bda24d1d54f949c315e8"
    "pytorch_cpuinfo 4bf314b3f04db2fd984fef38a7e278e702b74297ef0af592b73296edba02b9d4"
    "re2 a835fe55fbdcd8e80f38584ab22d0840662c67f2feb36bd679402da9641dc71e"
    "safeint 3ffbd9a2fdff45da77da3e7269e9aa512ea43bed5c38ce8fd8f3d1068a032c3f"
)

onnxruntime_source() {
    local folder="$1"
    # Most of the repository is tests, other languages' bindings and GPU code, so the clone fetches
    # only the files of the paths the CPU build reads. A copy in a folder here is cloned whole
    # instead: a partial clone of one fetches each missing file by itself, thousands of fetches.
    local partial=(--filter=blob:none)
    [ -d "$ORT_UPSTREAM" ] && partial=()
    git -c advice.detachedHead=false clone --quiet --depth 1 "${partial[@]}" --sparse \
        --branch "$ORT_TAG" "$ORT_UPSTREAM" "$folder" || return 1
    local got
    got="$(git -C "$folder" rev-parse HEAD)"
    if [ "$got" != "$ORT_COMMIT" ]; then
        echo "STOPPED: ONNX Runtime's $ORT_TAG tag now leads to commit $got, not $ORT_COMMIT." >&2
        echo "Nothing was built. Find out why the tag moved before trusting what it leads to." >&2
        return 1
    fi
    git -C "$folder" sparse-checkout set cmake include onnxruntime/core onnxruntime/contrib_ops/cpu \
        onnxruntime/lora orttraining/orttraining/training_ops/cpu tools/ci_build tools/python || return 1
    # ONNX Runtime's CMake takes an archive from mirror/<its address without https://> when one is
    # there, instead of downloading it.
    local entry name want url kept path have
    for entry in "${ORT_DEPS[@]}"; do
        name="${entry%% *}"
        want="${entry#* }"
        url="$(awk -F';' -v n="$name" '$1 == n { print $2 }' "$folder/cmake/deps.txt")"
        kept="$VOICE_SOURCES/${url#https://}"
        path="$folder/mirror/${url#https://}"
        if [ ! -f "$kept" ] || [ "$(sha256sum "$kept" | cut -d' ' -f1)" != "$want" ]; then
            mkdir -p "$(dirname "$kept")" || return 1
            curl -fsSL -o "$kept.part" "$url" || return 1
            mv "$kept.part" "$kept" || return 1
        fi
        have="$(sha256sum "$kept" | cut -d' ' -f1)"
        if [ "$have" != "$want" ]; then
            echo "STOPPED: $url has SHA-256 $have, not $want." >&2
            return 1
        fi
        mkdir -p "$(dirname "$path")" && cp "$kept" "$path" || return 1
    done
    mkdir -p "$VOICE_SOURCES/onnxruntime-$ORT_TAG" \
        && cp "$folder/LICENSE" "$folder/ThirdPartyNotices.txt" "$VOICE_SOURCES/onnxruntime-$ORT_TAG/" || return 1
    git -C "$folder" apply "$ORT_PATCH" || return 1
}

onnxruntime_build() {
    local source="$1" system="$2" operators="$3" build="$4" out="$5"
    local target
    case "$system" in
        linux) target="x86_64-linux-gnu.2.28" ;;
        windows) target="x86_64-windows-gnu" ;;
        android)
            if [ ! -f "${NDK_ROOT:-}/build/cmake/android.toolchain.cmake" ]; then
                echo "onnxruntime_build: NDK_ROOT names no Android NDK" >&2
                return 1
            fi
            if ! [[ "${ANDROID_API:-}" =~ ^[0-9]+$ ]]; then
                echo "onnxruntime_build: ANDROID_API names no Android API level" >&2
                return 1
            fi ;;
        *) echo "onnxruntime_build: no system called $system" >&2; return 1 ;;
    esac
    rm -rf "$build" && mkdir -p "$build/tools" "$build/findroot" "$out" || return 1

    # The script that cuts the build down to the listed operators needs the flatbuffers Python
    # module, taken from the flatbuffers archive already checked into mirror/.
    local flatbuffers
    flatbuffers="$(find "$source/mirror" -path '*google/flatbuffers/*' -name '*.zip')"
    unzip -q "$flatbuffers" '*/python/flatbuffers/*' -d "$build/python" || return 1
    local cmake_build="$build/cmake"
    PYTHONPATH="$(echo "$build"/python/*/python)" python3 \
        "$source/tools/ci_build/reduce_op_kernels.py" "$operators" \
        --cmake_build_dir "$cmake_build" --is_extended_minimal_build_or_higher || return 1

    # The same build on every system: minimal, the listed operators only, no telemetry.
    local options=(
        -DCMAKE_BUILD_TYPE=Release
        -DCMAKE_CXX_SCAN_FOR_MODULES=OFF
        -DFETCHCONTENT_TRY_FIND_PACKAGE_MODE=NEVER
        -DPython_EXECUTABLE="$(command -v python3)"
        -Donnxruntime_BUILD_SHARED_LIB=ON -Donnxruntime_BUILD_UNIT_TESTS=OFF
        -Donnxruntime_BUILD_BENCHMARKS=OFF
        -Donnxruntime_MINIMAL_BUILD=ON -Donnxruntime_EXTENDED_MINIMAL_BUILD=ON
        -Donnxruntime_MINIMAL_BUILD_CUSTOM_OPS=ON -Donnxruntime_REDUCED_OPS_BUILD=ON
        -Donnxruntime_DISABLE_ML_OPS=ON -Donnxruntime_DISABLE_RTTI=ON
        -Donnxruntime_DISABLE_EXCEPTIONS=OFF -DONNX_MINIMAL_BUILD=ON
        -Donnxruntime_USE_TELEMETRY=OFF -Donnxruntime_ENABLE_MEMLEAK_CHECKER=OFF
        -Donnxruntime_USE_DML=OFF -Donnxruntime_USE_WINML=OFF -Donnxruntime_USE_MIMALLOC=OFF
        -Donnxruntime_ENABLE_PYTHON=OFF -Donnxruntime_USE_XNNPACK=OFF
        -Donnxruntime_BUILD_FOR_NATIVE_MACHINE=OFF
        -Donnxruntime_ENABLE_DELAY_LOADING_WIN_DLLS=OFF -Donnxruntime_RUN_ONNX_TESTS=OFF
        -Donnxruntime_GENERATE_TEST_REPORTS=OFF -Donnxruntime_USE_VCPKG=OFF
    )

    if [ "$system" = android ]; then
        # The NDK's own CMake setup, for the oldest Android the library must load on, on a 64-bit
        # ARM processor, set up the way ONNX Runtime's tools/ci_build/build.py sets up an Android
        # build. Flexible page sizes
        # lay the library out for phones with 16 KB memory pages as well as 4 KB ones, as
        # libmoonshine.so is. KleidiAI is on, as in Moonshine's own build: build.py turns it on for
        # every 64-bit ARM Android build. -g0 leaves debugging information out. The linker's map
        # names the file every part of the library came from, for the license check. The prefix
        # maps write fixed names in place of this run's folders, so two builds come out byte for
        # byte the same.
        local flags="-g0 -ffile-prefix-map=$source=onnxruntime -ffile-prefix-map=$cmake_build=build"
        flags="$flags -ffile-prefix-map=$NDK_ROOT=ndk"
        cmake -S "$source/cmake" -B "$cmake_build" -G Ninja --compile-no-warning-as-error -Wno-dev \
            -DCMAKE_TOOLCHAIN_FILE="$NDK_ROOT/build/cmake/android.toolchain.cmake" \
            -DANDROID_USE_LEGACY_TOOLCHAIN_FILE=OFF \
            -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM="android-$ANDROID_API" \
            -DANDROID_MIN_SDK="$ANDROID_API" \
            -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
            -DCMAKE_C_FLAGS="$flags" -DCMAKE_CXX_FLAGS="$flags" \
            -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-Map=$build/libonnxruntime.so.map" \
            "${options[@]}" -Donnxruntime_USE_KLEIDIAI=ON || return 1
        ninja -C "$cmake_build" -j "${ORT_JOBS:-$(nproc)}" onnxruntime || return 1
        cp "$cmake_build/libonnxruntime.so" "$build/libonnxruntime.unstripped.so" || return 1
        "$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded \
            -o "$out/libonnxruntime.so" "$cmake_build/libonnxruntime.so" || return 1
        return 0
    fi

    # CMake wants each tool as one program, so each gets a one-line script that calls Zig.
    local tool
    for tool in "cc:cc" "cxx:c++"; do
        printf '#!/bin/sh\nexec "%s" %s -target %s "$@"\n' "$ZIG" "${tool#*:}" "$target" \
            >"$build/tools/${tool%%:*}"
    done
    for tool in ar ranlib rc; do
        printf '#!/bin/sh\nexec "%s" %s "$@"\n' "$ZIG" "$tool" >"$build/tools/$tool"
    done
    chmod +x "$build"/tools/*
    # The find-root settings keep CMake from using this machine's own copies of the dependencies
    # (it found the system's abseil without them), which would build against the wrong versions.
    cat >"$build/toolchain.cmake" <<EOF
set(CMAKE_SYSTEM_NAME $([ "$system" = linux ] && echo Linux || echo Windows))
set(CMAKE_SYSTEM_PROCESSOR x86_64)
set(CMAKE_C_COMPILER "$build/tools/cc")
set(CMAKE_CXX_COMPILER "$build/tools/cxx")
set(CMAKE_AR "$build/tools/ar")
set(CMAKE_RANLIB "$build/tools/ranlib")
set(CMAKE_RC_COMPILER "$build/tools/rc")
set(CMAKE_FIND_ROOT_PATH "$build/findroot")
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE ONLY)
EOF

    # Windows ignores case in file names and ONNX Runtime's sources include <Windows.h> and others
    # with capitals, while MinGW's headers are all lower case: one forwarding header each.
    local shim="$build/shim" header
    mkdir -p "$shim"
    for header in Windows:windows Winver:winver PathCch:pathcch DbgHelp:dbghelp; do
        printf '#include <%s.h>\n' "${header#*:}" >"$shim/${header%%:*}.h"
    done

    # -g0: Zig otherwise always adds debugging information. -fno-sanitize=all: Zig turns on its
    # undefined-behavior checks when nothing is optimized; Release optimizes, so this only makes
    # sure. The prefix maps write fixed names in place of this run's folders, so two builds come
    # out byte for byte the same.
    local flags="-g0 -fno-sanitize=all -I$shim -ffile-prefix-map=$source=onnxruntime"
    flags="$flags -ffile-prefix-map=$cmake_build=build -ffile-prefix-map=$(dirname "$ZIG")=zig"
    cmake -S "$source/cmake" -B "$cmake_build" -G Ninja --compile-no-warning-as-error -Wno-dev \
        -DCMAKE_TOOLCHAIN_FILE="$build/toolchain.cmake" \
        -DCMAKE_C_FLAGS="$flags" -DCMAKE_CXX_FLAGS="$flags" \
        -DCMAKE_RC_FLAGS="/:auto-includes gnu -I$shim" \
        -DCMAKE_SHARED_LINKER_FLAGS="-s" \
        "${options[@]}" -Donnxruntime_USE_KLEIDIAI=OFF || return 1
    ninja -C "$cmake_build" -j "${ORT_JOBS:-$(nproc)}" onnxruntime || return 1

    if [ "$system" = linux ]; then
        cp "$cmake_build/libonnxruntime.so.1" "$out/libonnxruntime.so.1" || return 1
    else
        cp "$cmake_build/onnxruntime.dll" "$out/onnxruntime.dll" \
            && cp "$cmake_build/onnxruntime.dll.a" "$out/onnxruntime.lib" || return 1
    fi
}
