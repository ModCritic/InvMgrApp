#!/usr/bin/env bash
# Builds the two signed InvMgr Android apps, Google Play's and GitHub Releases', and checks them.
#
# Run it yourself, in your own terminal:
#
#     tools/android/build-release.sh
#
# Google Play's carries Google's Play Age Signals library, which California and Alabama require
# of apps on Google Play from 2027; GitHub's carries no Google code. Nothing else differs.
#
# It asks for the keystore's two passwords without showing them, builds each, and then checks
# what came out instead of trusting it:
#
#   - the APK is not debuggable, which is what Substrate quietly builds if anything about
#     the keystore is wrong;
#   - the APK and the bundle are both signed with the key in the keystore, compared by
#     fingerprint;
#   - the bundle carries the same code as the APK, file by file, so a check of one holds
#     for the other;
#   - every file in the APK and the bundle has one proven origin in tools/licenses/registry.toml,
#     and every license obligation is met or carries a recorded decision (tools/licenses/check.py);
#   - Google's classes are in Play's APK and not in GitHub's;
#
# and then deletes every file under target/ that holds either password. Substrate writes
# them in plain text into the Gradle project it generates, and this cleans up whatever
# else picked them up too, found by searching for the passwords themselves.
#
# Everything is copied to target/release/, named for its version, so the next ordinary build
# cannot overwrite it: InvMgr-<version>.aab is what gets uploaded to Google Play (with
# InvMgr-<version>-play.apk and -play-bom/ beside it for checking), and InvMgr-<version>.apk is
# what goes on the GitHub Release, with -bom/ as before.
#
# For a dry run against a throwaway key, set INVMGR_KEYSTORE and INVMGR_KEY_ALIAS. The
# output then goes to target/release-TEST-KEY/ instead, so it cannot be mistaken for the
# real thing. Name the key file .jks or .keystore: Substrate checks the extension, and any
# other name makes it build Debug, which the debuggable check below then stops.

set -euo pipefail
cd "$(dirname "$0")/../.."

REAL_KEYSTORE="$HOME/invmgr-release.jks"
KEYSTORE="${INVMGR_KEYSTORE:-$REAL_KEYSTORE}"
ALIAS="${INVMGR_KEY_ALIAS:-invmgr}"
GRAALVM_HOME="${GRAALVM_HOME:-$HOME/graalvm-svm-java17-linux-gluon-22.1.0.1-Final}"
BUILD_TOOLS="$(ls -d "$HOME"/.gluon/substrate/Android/build-tools/*/ | sort -V | tail -1)"
GVM=target/gluonfx/aarch64-android/gvm

if [ "$KEYSTORE" = "$REAL_KEYSTORE" ]; then
    OUT=target/release
else
    OUT=target/release-TEST-KEY
fi

# Everything the build needs, checked before asking for anything. Maven lives in
# ~/.local/bin, which a new terminal does not always have on its PATH: the first real run
# stopped at "mvn: command not found", after the passwords.
MVN="$(command -v mvn || echo "$HOME/.local/bin/mvn")"
for tool in "$MVN" keytool python3 "$BUILD_TOOLS/aapt2" "$BUILD_TOOLS/apksigner"; do
    command -v "$tool" >/dev/null || { echo "Cannot find $tool" >&2; exit 1; }
done
[ -d "$GRAALVM_HOME" ] || { echo "No GraalVM at $GRAALVM_HOME" >&2; exit 1; }
[ -f "$KEYSTORE" ] || { echo "No keystore at $KEYSTORE" >&2; exit 1; }
export GRAALVM_HOME

# Substrate copies target/classes into a new temporary folder several times a build and never
# deletes them (ClassPath.java in Substrate 0.0.69), about 290 MB each. Where /tmp is held in
# memory that fills it, so the copies go to a folder under target/ instead, emptied after each
# build.
SUBSTRATE_TMP="$PWD/target/substrate-tmp"
mkdir -p "$SUBSTRATE_TMP"
export MAVEN_OPTS="${MAVEN_OPTS:+$MAVEN_OPTS }-Djava.io.tmpdir=$SUBSTRATE_TMP"

# The Licenses page's files are written by a script and committed. Stale ones would ship a page
# that no longer says what notices.toml says, so stop before the long build rather than after it.
python3 tools/licenses/notices.py --check || exit 1

read -rsp "Keystore password: " INVMGR_STORE_PASSWORD
echo
read -rsp "Key password (press Enter if it is the same): " INVMGR_KEY_PASSWORD
echo
[ -n "$INVMGR_STORE_PASSWORD" ] || { echo "An empty password cannot be right." >&2; exit 1; }
[ -n "$INVMGR_KEY_PASSWORD" ] || INVMGR_KEY_PASSWORD="$INVMGR_STORE_PASSWORD"
export INVMGR_STORE_PASSWORD INVMGR_KEY_PASSWORD

# Prints stdin with both passwords replaced, for anything shown after the build.
mask() {
    python3 -c 'import os, sys
text = sys.stdin.read()
for name in ("INVMGR_STORE_PASSWORD", "INVMGR_KEY_PASSWORD"):
    text = text.replace(os.environ[name], "****")
sys.stdout.write(text)'
}

# Deletes every file under target/ holding either password, and stops the Gradle daemon the
# build started, which keeps them in its environment for hours otherwise. Runs however the
# script ends. The passwords reach grep through a pipe, never its command line.
scrub() {
    local found
    found="$(printf '%s\n%s\n' "$INVMGR_STORE_PASSWORD" "$INVMGR_KEY_PASSWORD" \
        | grep -rlF -f - target/ 2>/dev/null || true)"
    if [ -n "$found" ]; then
        echo "Deleting files that held a password:"
        printf '%s\n' "$found" | sed 's/^/    /'
        printf '%s\n' "$found" | while IFS= read -r file; do rm -f -- "$file"; done
    fi
    if [ -x "$GVM/android_project/gradlew" ]; then
        (cd "$GVM/android_project" && ./gradlew --stop >/dev/null 2>&1) || true
    fi
}
trap scrub EXIT

# The key first: that the alias exists, and its fingerprint to hold the build against.
KEY_SHA="$(keytool -list -v -keystore "$KEYSTORE" -alias "$ALIAS" \
    -storepass:env INVMGR_STORE_PASSWORD 2>&1 | mask | awk '/SHA256:/ {print $2; exit}')" || true
if [ -z "$KEY_SHA" ]; then
    echo "Could not read the key \"$ALIAS\" from $KEYSTORE: a wrong password or alias." >&2
    exit 1
fi
KEY_SHA="$(printf '%s' "$KEY_SHA" | tr -d ':' | tr 'A-F' 'a-f')"
echo "Key \"$ALIAS\" found. Building; this takes a few minutes."

# Two builds, since 2026-11-22. Google Play's carries Google's Play Age Signals library, which
# California and Alabama require of apps on Google Play from 2027 (PlayAgeSignal in src/android
# says what it does); the build for GitHub Releases carries no Google code. Each is checked on its
# own, the same way, and each APK's code is checked for Google's classes: required in Play's,
# refused in GitHub's.
GOOGLE_CODE='
import sys, zipfile
z = zipfile.ZipFile(sys.argv[1])
code = b"".join(z.read(n) for n in z.namelist() if n.endswith(".dex"))
found = b"Lcom/google/android/gms/" in code or b"Lcom/google/android/play/" in code
sys.exit(0 if found == (sys.argv[2] == "play") else 1)
'

# build_and_check <play|github>: builds one signed variant into $GVM and checks it; sets VERSION,
# BADGING and BOM for the copying that follows.
build_and_check() {
    local kind="$1" profiles="-Pandroid,release"
    LOG="target/release-build-$kind.log"
    if [ "$kind" = "play" ]; then
        profiles="-Pandroid,release,play"
    else
        # Maven never deletes from target/classes, so the Play build's dependency line would
        # still be there and put Google's library in this one too.
        rm -f target/classes/META-INF/substrate/dalvik/android-dependencies.txt
    fi
    echo "Building the $kind variant; this takes a few minutes."

    # The license check below reads this build's own link and compile logs; this marks which are new.
    mkdir -p target
    touch target/.release-build-start
    if ! "$MVN" -B "$profiles" -Dinvmgr.keystore="$KEYSTORE" -Dinvmgr.keyAlias="$ALIAS" \
            gluonfx:build gluonfx:package > "$LOG" 2>&1; then
        rm -rf "${SUBSTRATE_TMP:?}"/classes*
        echo "The $kind build failed. Its last lines:" >&2
        tail -30 "$LOG" | mask >&2
        exit 1
    fi
    rm -rf "${SUBSTRATE_TMP:?}"/classes*

    APK="$GVM/InvMgr.apk"
    AAB="$GVM/InvMgr.aab"
    BADGING="$("$BUILD_TOOLS/aapt2" dump badging "$APK")"
    if printf '%s\n' "$BADGING" | grep -q "application-debuggable"; then
        echo "FAILED: the $kind APK is debuggable, so Substrate built Debug. Its log says why:" >&2
        grep -i "key store\|keystore" "$LOG" | mask >&2 || true
        exit 1
    fi

    APK_SHA="$("$BUILD_TOOLS/apksigner" verify --print-certs "$APK" \
        | awk -F': ' '/Signer #1 certificate SHA-256 digest/ {print $2; exit}')"
    AAB_SHA="$(keytool -printcert -jarfile "$AAB" | awk '/SHA256:/ {print $2; exit}' \
        | tr -d ':' | tr 'A-F' 'a-f')"
    if [ "$APK_SHA" != "$KEY_SHA" ] || [ "$AAB_SHA" != "$KEY_SHA" ]; then
        echo "FAILED: the $kind build is not signed with the key \"$ALIAS\"." >&2
        echo "    key $KEY_SHA" >&2
        echo "    apk ${APK_SHA:-none}" >&2
        echo "    aab ${AAB_SHA:-none}" >&2
        exit 1
    fi

    if ! python3 -c "$GOOGLE_CODE" "$APK" "$kind"; then
        if [ "$kind" = "play" ]; then
            echo "FAILED: the Play build carries no Google Play Age Signals code; the play profile did not take." >&2
        else
            echo "FAILED: the GitHub build carries Google's code; a Play build's leftovers reached it." >&2
        fi
        exit 1
    fi

    # The license check reads the APK, and Play gets the bundle. Both come out of one Gradle run;
    # this holds them to it for every class file and native library, compared by hash.
    if ! python3 - "$APK" "$AAB" <<'EOF'
import hashlib, sys, zipfile

def code(path, prefix):
    found = {}
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if name.startswith(prefix) and name.endswith((".dex", ".so")):
                inside = name[len(prefix):]
                inside = inside[len("dex/"):] if inside.startswith("dex/") else inside
                found[inside] = hashlib.sha256(z.read(name)).hexdigest()
    return found

apk, aab = code(sys.argv[1], ""), code(sys.argv[2], "base/")
sys.exit(0 if apk and apk == aab else 1)
EOF
    then
        echo "FAILED: the $kind bundle's code is not the APK's, so the APK's checks say nothing about it." >&2
        exit 1
    fi

    # The license check proves where every byte of the APK and the bundle came from. For the native
    # library that takes the linker's map, which the build does not write. So the link is rerun from
    # this build's own log with -Wl,-Map added, and the result has to be byte-identical to the library
    # the build made; otherwise the map would describe something else.
    local link_log compile_log linked link_command relink
    link_log="$(find target/gluonfx/log -name 'process-link-*.log' -newer target/.release-build-start | sort | tail -1)"
    compile_log="$(find target/gluonfx/log -name 'process-compile-*.log' -newer target/.release-build-start | sort | tail -1)"
    linked="$PWD/target/gluonfx/aarch64-android/libInvMgr.so"
    BOM="target/release-bom-$kind"
    if [ -z "$link_log" ] || [ -z "$compile_log" ]; then
        echo "FAILED: the $kind build wrote no link or compile log, so its native library cannot be checked." >&2
        exit 1
    fi
    rm -rf "$BOM"
    mkdir -p "$BOM"
    link_command="$(sed -n '/^Command Line/{n;n;p}' "$link_log")"
    relink="${link_command/-o $linked/-o $PWD/$BOM/relinked.so -Wl,-Map=$PWD/$BOM/libsubstrate.map}"
    if [ "$relink" = "$link_command" ] || ! (cd "$GVM" && eval "$relink") > "$BOM/relink.log" 2>&1 \
            || ! cmp -s "$BOM/relinked.so" "$linked"; then
        echo "FAILED: relinking the $kind build with a map did not reproduce the library, so the map cannot be trusted." >&2
        exit 1
    fi
    rm "$BOM/relinked.so"
    cp "$link_log" "$BOM/link.log"
    cp "$compile_log" "$BOM/compile.log"
    cp "$linked" "$BOM/libInvMgr.so"

    # Run here because a release is the one build that leaves this machine, and 1.0.0 went out
    # without any check: the old one would have failed then, on a class nobody had recorded.
    local check=(--build target --native-map "$BOM/libsubstrate.map" --linked "$BOM/libInvMgr.so" --compile-log "$BOM/compile.log")
    local report="target/release-licenses-$kind.log"
    if ! { python3 tools/licenses/check.py apk "$APK" "${check[@]}" \
            && { [ "$kind" != "play" ] || python3 tools/licenses/check.py aab "$AAB" "${check[@]}"; }; } \
            > "$report" 2>&1; then
        echo "FAILED: the license check found something in the $kind build without a proven origin, or an obligation not met." >&2
        echo "Do not upload this build. The whole report is in $report:" >&2
        grep -E "^(PROBLEM|  .*: no |NO PROVEN|CLAIMED)" "$report" | sort -u | head -40 >&2
        exit 1
    fi

    VERSION="$(printf '%s\n' "$BADGING" | sed -n "s/^package: .*versionCode='\([0-9]*\)' versionName='\([^']*\)'.*/\2-\1/p")"
}

mkdir -p "$OUT"

# Google Play's: the bundle is what gets uploaded; its APK and checking files are kept beside it.
build_and_check play
cp "$AAB" "$OUT/InvMgr-$VERSION.aab"
cp "$APK" "$OUT/InvMgr-$VERSION-play.apk"
rm -rf "$OUT/InvMgr-$VERSION-play-bom"
cp -r "$BOM" "$OUT/InvMgr-$VERSION-play-bom"
PLAY_VERSION="$VERSION"

# GitHub Releases': the APK, under the names a Release has always used.
build_and_check github
if [ "$VERSION" != "$PLAY_VERSION" ]; then
    echo "FAILED: the two builds have different versions ($PLAY_VERSION, $VERSION)." >&2
    exit 1
fi
cp "$APK" "$OUT/InvMgr-$VERSION.apk"
# The map, the logs and the unstripped library: what the license check needs to check this
# release again later, with the release folder's source bundles.
rm -rf "$OUT/InvMgr-$VERSION-bom"
cp -r "$BOM" "$OUT/InvMgr-$VERSION-bom"

echo "OK: two release builds, not debuggable, signed with \"$ALIAS\" ($KEY_SHA), licenses checked."
printf '%s\n' "$BADGING" | grep "^package:"
echo "Upload this one to Google Play: $OUT/InvMgr-$VERSION.aab"
echo "Attach this one to the GitHub Release: $OUT/InvMgr-$VERSION.apk"
