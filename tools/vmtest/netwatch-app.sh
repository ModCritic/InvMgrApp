#!/usr/bin/env bash
# usage: tools/vmtest/netwatch-app.sh <InvMgr jar> <recording.wav> [netwatch.py options]
#
# Watches everything the desktop app sends over the network, Voice Command included, with
# netwatch.py: builds a bundle of a Linux JDK, the jar, a recording (16-bit WAV) and the two files in
# netwatch-app/, then has netwatch.py run netwatch-app/run-app.sh in a test VM, which starts the app
# on a virtual screen with Voice Command on and the recording in place of a microphone, and presses
# the microphone button. Installs the virtual screen (Xvfb) in the VM's throwaway layer.
# The JDK is the installer build's Temurin 17 for Linux, or TEMURIN_HOME.
set -euo pipefail
[ $# -ge 2 ] || { sed -n '2,10p' "$0"; exit 2; }
HERE="$(cd "$(dirname "$0")" && pwd)"
JDK="${TEMURIN_HOME:-$HOME/ClaudeWorkspace/InvMgr-build/temurin/jdk-17.0.21+9}"
BUNDLE="$HOME/ClaudeWorkspace/LinuxVMs/netwatch-app-bundle"
[ -x "$JDK/bin/java" ] || { echo "STOPPED: no JDK at $JDK" >&2; exit 1; }
rm -rf "$BUNDLE"
mkdir -p "$BUNDLE"
# netwatch.py copies the bundle into the VMs' shared folder, so this one is not needed afterwards.
trap 'rm -rf "$BUNDLE"' EXIT
cp -a "$JDK" "$BUNDLE/jdk"
cp "$1" "$BUNDLE/invmgr.jar"
cp "$2" "$BUNDLE/recording.wav"
cp "$HERE/netwatch-app/run-app.sh" "$HERE/netwatch-app/Drive.java" "$BUNDLE/"
cd "$HERE"
python3 netwatch.py "$BUNDLE" "sh run-app.sh" --install xorg-x11-server-Xvfb "${@:3}"
