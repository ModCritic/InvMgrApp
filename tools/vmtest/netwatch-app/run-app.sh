#!/bin/sh
# Runs InvMgr from its jar on a virtual screen, with Voice Command switched on and a recording in
# place of the microphone, presses the microphone button (Drive.java), waits while it listens, and
# closes the app. Then prints the app's output and the folder the speech recognizer unpacks itself
# into, which exists only if the recognizer was really opened.
#
# Run from a folder holding jdk/ (a Linux JDK 17), invmgr.jar, recording.wav (16-bit) and
# Drive.java; netwatch-app.sh assembles one. The app's data goes to a fresh folder in /tmp, removed
# at the end. The screenshot goes to $NETWATCH_OUT, named after $NETWATCH_LABEL, when netwatch.py
# sets them.
set -u
here=$(pwd)
data=$(mktemp -d /tmp/netwatch-app.XXXXXX)
mkdir -p "$data/InvMgr"
printf 'hideSystemBars=false\nvoiceCommand=true\nvoiceInput=\n' > "$data/InvMgr/settings.txt"

Xvfb :55 -screen 0 1600x900x24 -nolisten tcp > "$data/xvfb.log" 2>&1 &
screen=$!
sleep 2
export DISPLAY=:55

# The two Prism settings make JavaFX draw with OpenGL on a virtual screen instead of falling back
# to software, which draws no 3D at all, and the app refuses to start without 3D.
XDG_DATA_HOME="$data" "$here/jdk/bin/java" -Dprism.forceGPU=true -Dprism.order=es2 \
    -Dinvmgr.voiceFeed="$here/recording.wav" -jar "$here/invmgr.jar" > "$data/app.log" 2>&1 &
app=$!

"$here/jdk/bin/java" "$here/Drive.java" 30000 "${NETWATCH_OUT:-$data}/${NETWATCH_LABEL:-run}-screen.png"
driven=$?

kill "$app"
wait "$app"
kill "$screen"
wait "$screen"
echo "--- the app's output:"
cat "$data/app.log"
echo "--- what Voice Command unpacked:"
ls "$data/InvMgr/voice" 2>&1
rm -rf "$data"
exit "$driven"
