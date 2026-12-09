#!/usr/bin/env python3
"""
How smoothly Voice Command's listening lines move on a phone, measured two ways, with nobody
speaking.

1. THE APP'S OWN COUNT. The verbose topic "listening" makes ListeningMeter print, once a second
   while the lines are blue, how many frames the app drew, in how many the lines actually moved,
   how many frames were missed, how often the moment the lines draw moved on unevenly, the longest
   gap between frames and the longest Voice Command's own work in a frame took; then the same for
   the whole sentence.

2. ANDROID'S COUNT OF WHAT REACHED THE SCREEN. `dumpsys SurfaceFlinger --latency <window>` gives
   the time each of a window's last 127 frames was put on the screen. The history is cleared once
   the voice is under way and read every second after that, so the result covers only frames shown
   while the lines follow the voice. A frame the app skipped because nothing changed shows up here
   as a gap, the same as a frame it was too slow to draw. Gaps over RESTING_GAP_MS are counted as
   the lines resting in a pause; a gap between MISSED_GAP_MS and that is a dropped frame, which
   looks choppy.

A recording plays in place of the microphone, through InvMgrActivity's FEED_FILE hook, which only a
debuggable build has. It arrives at the pace a microphone would deliver it.

usage:
    . tools/android/adb-env.sh
    python3 tools/android/listening_frames.py <recording.wav> --tap X,Y [--runs 3]
    python3 tools/android/listening_frames.py --microphone 6 --tap X,Y

The second form listens to the real microphone for that many seconds instead, with nobody
expected to speak, and reports how its loudness readings arrived: the most any came after the
earliest one implies it should have (the listening lines wait ListeningBars.DELAY_MS for them,
which leaves 37.5 ms for this), and how long the microphone took to deliver its first sound.

The recording must be 16 kHz, mono, 16-bit. --tap is a point of bare floor in the room, in screen
pixels, where three quick taps open Voice Command; choose one from a screenshot. Voice Command must
already be on in Menu > Settings. The app's saved room is not touched: each run ends by pressing
Back, which closes Add Item without adding anything.
"""

import argparse
import math
import os
import re
import statistics
import sys
import tempfile
import time
import wave

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import device_suite as phone  # noqa: E402

FEED_ON_PHONE = "/data/local/tmp/invmgr-voice-feed.pcm"
FEED_IN_APP = "files/voice-feed.pcm"
ARRIVALS = re.compile(r"Voice Command: (\d+) readings, the latest ([\d.-]+) ms after the earliest; "
                      r"first sound ([\d.-]+) ms after recording started")
METER = re.compile(r"InvMgr\[listening\] (second|sentence) frames=(\d+) lively=(\d+) moved=(\d+) "
                   r"waited=(\d+) uneven=(\d+) missed=(\d+) longestGap=([\d.]+) longestWork=([\d.]+)")
# A gap between two frames shown on screen longer than this means one was missed at 60 a second.
MISSED_GAP_MS = 20.0
# A gap longer than this is the lines resting at the bottom in a pause, with nothing to draw,
# rather than frames that should have come and did not.
RESTING_GAP_MS = 100.0
# SurfaceFlinger writes this for a frame whose time is not known yet.
PENDING = (1 << 63) - 1


def speech_span(path):
    """Where the voice is in the recording, in seconds: the first and last 50 ms that are 12 dB
    louder than the recording's quiet parts. The same test the lines use to turn blue."""
    with wave.open(path) as w:
        if (w.getframerate(), w.getnchannels(), w.getsampwidth()) != (16000, 1, 2):
            sys.exit("%s must be 16 kHz, mono, 16-bit" % path)
        raw = w.readframes(w.getnframes())
    samples = memoryview(raw).cast("h")
    step = 800
    levels = []
    for start in range(0, len(samples) - step, step):
        chunk = samples[start:start + step]
        rms = math.sqrt(sum(s * s for s in chunk) / step)
        levels.append(20 * math.log10(rms / 32768) if rms > 0 else -90.0)
    quiet = sorted(levels)[len(levels) // 10]
    loud = [i for i, db in enumerate(levels) if db >= quiet + 12 and db >= -55]
    if not loud:
        sys.exit("no voice found in %s" % path)
    return raw, loud[0] * 0.05, (loud[-1] + 1) * 0.05


def put_feed(raw):
    """Copies the recording into the app's private files folder, where the app plays it once."""
    with tempfile.NamedTemporaryFile(suffix=".pcm", delete=False) as out:
        out.write(raw)
        local = out.name
    try:
        phone.adb("push", local, FEED_ON_PHONE)
    finally:
        os.unlink(local)
    phone.shell("run-as %s mkdir -p files" % phone.PKG)
    phone.shell("run-as %s sh -c 'cat %s > %s'" % (phone.PKG, FEED_ON_PHONE, FEED_IN_APP))
    phone.shell("rm -f " + FEED_ON_PHONE)


def launch():
    """Starts the app with the listening topic on, and waits until it has a scene."""
    phone.wake()
    phone.adb("logcat", "-c")
    phone.shell("am force-stop " + phone.PKG)
    phone.shell("am start -n %s --es verbose listening" % phone.ACT)
    for _ in range(45):
        if "android true, reserving SystemInsets" in phone.adb("logcat", "-d"):
            break
        time.sleep(1)
    else:
        sys.exit("the app did not report a scene within 45 s")
    if "verbose logging asked for: listening" not in phone.adb("logcat", "-d"):
        sys.exit("the app did not take the listening topic: is this build older than the topic?")
    time.sleep(4)


def window_layer():
    """The SurfaceFlinger layer the app draws into."""
    names = [n.strip() for n in phone.shell("dumpsys SurfaceFlinger --list").splitlines()
             if "InvMgrActivity" in n]
    surface = [n for n in names if n.startswith("SurfaceView")]
    if surface:
        return surface[0]
    if names:
        return names[0]
    sys.exit("no SurfaceFlinger layer for the app; is it on screen?")


def shown_frames(layer):
    """The times, in nanoseconds, at which the layer's recent frames reached the screen."""
    out = phone.shell("dumpsys SurfaceFlinger --latency '%s'" % layer).split("\n")
    times = []
    for line in out[1:]:
        parts = line.split()
        if len(parts) == 3:
            shown = int(parts[1])
            if 0 < shown < PENDING:
                times.append(shown)
    return times


def remove_feed():
    """Deletes the recording if the app never played it, so a real sentence later uses the
    microphone rather than this recording."""
    phone.shell("run-as %s rm -f %s" % (phone.PKG, FEED_IN_APP))


def open_listening(tap):
    """Three quick taps on bare floor, until the app says it is playing the recording. A tap
    while Add Item is still closing from the last run is not on bare floor, so it can take two
    tries."""
    x, y = tap
    for _ in range(3):
        phone.shell("input tap %d %d & sleep 0.12; input tap %d %d & sleep 0.12; input tap %d %d"
                    % (x, y, x, y, x, y))
        tapped = time.time()
        for _ in range(6):
            time.sleep(0.5)
            if "in place of the microphone" in phone.adb("logcat", "-d"):
                return tapped
        time.sleep(2)
    sys.exit("three quick taps at %d,%d did not start Voice Command with the recording; is it on in "
             "Settings, is that bare floor, and is this a debuggable build with the feed hook?" % tap)


def one_run(raw, start_s, end_s, tap):
    put_feed(raw)
    try:
        phone.adb("logcat", "-c")
        layer = window_layer()
        tapped = open_listening(tap)
        return measure(layer, tapped, start_s, end_s)
    finally:
        remove_feed()


def measure(layer, tapped, start_s, end_s):
    # The recording starts once listening has started, a moment after the third tap; leave a
    # second's margin at each end of the voice so the gray lines never count.
    time.sleep(max(0.0, start_s + 1.0 - (time.time() - tapped)))
    phone.shell("dumpsys SurfaceFlinger --latency-clear '%s'" % layer)
    shown = set()
    while time.time() - tapped < end_s - 0.5:
        time.sleep(1.0)
        shown.update(shown_frames(layer))
    for _ in range(20):
        if "InvMgr[listening] sentence" in phone.adb("logcat", "-d"):
            break
        time.sleep(1)
    phone.shell("input keyevent KEYCODE_BACK")
    time.sleep(3)
    log = phone.adb("logcat", "-d")
    meter = [m.groups() for m in METER.finditer(log)]
    return sorted(shown), meter, ARRIVALS.findall(log)


def microphone_run(seconds, tap):
    """Listens to the real microphone for a while, then closes Add Item, and returns how the
    readings arrived."""
    remove_feed()
    phone.adb("logcat", "-c")
    x, y = tap
    phone.shell("input tap %d %d & sleep 0.12; input tap %d %d & sleep 0.12; input tap %d %d"
                % (x, y, x, y, x, y))
    time.sleep(seconds)
    phone.shell("input keyevent KEYCODE_BACK")
    time.sleep(3)
    return ARRIVALS.findall(phone.adb("logcat", "-d"))


def summarize_screen(times):
    gaps = [(b - a) / 1e6 for a, b in zip(times, times[1:])]
    if not gaps:
        return "no frames reached the screen"
    moving = [g for g in gaps if g <= RESTING_GAP_MS]
    resting = [g for g in gaps if g > RESTING_GAP_MS]
    dropped = sum(1 for g in moving if g > MISSED_GAP_MS)
    span = (times[-1] - times[0]) / 1e9
    moving_s = sum(moving) / 1000
    ordered = sorted(moving) or [0.0]
    return ("%d frames in %.1f s; while moving %.1f a second, gap median %.1f ms, 95th %.1f ms, "
            "%d dropped (%.0f-%.0f ms) of %d; %d rests over %.0f ms, longest %.0f ms"
            % (len(times), span, len(moving) / moving_s if moving_s else 0.0,
               statistics.median(ordered), ordered[int(len(ordered) * 0.95)], dropped,
               MISSED_GAP_MS, RESTING_GAP_MS, len(moving), len(resting), RESTING_GAP_MS,
               max(resting) if resting else 0.0))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("recording", nargs="?")
    parser.add_argument("--tap", required=True, help="X,Y of bare floor, in screen pixels")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--microphone", type=float, metavar="SECONDS",
                        help="listen to the real microphone this long instead of playing a recording")
    args = parser.parse_args()
    tap = tuple(int(v) for v in args.tap.split(","))
    if args.microphone:
        launch()
        for run in range(1, args.runs + 1):
            for count, latest, first in microphone_run(args.microphone, tap):
                print("run %d, microphone: %s readings, the latest %s ms after the earliest; first sound "
                      "%s ms after recording started" % (run, count, latest, first))
        return
    if not args.recording:
        parser.error("give a recording, or --microphone SECONDS")
    raw, start_s, end_s = speech_span(args.recording)
    print("voice from %.2f s to %.2f s of the recording" % (start_s, end_s))
    launch()
    for run in range(1, args.runs + 1):
        times, meter, arrivals = one_run(raw, start_s, end_s, tap)
        print("run %d, on screen: %s" % (run, summarize_screen(times)))
        for count, latest, first in arrivals:
            print("run %d, phone: %s readings, the latest %s ms after the earliest" % (run, count, latest))
        for kind, frames, lively, moved, waited, uneven, missed, gap, work in meter:
            print("run %d, app %-8s frames %s, with something to show %s, lines moved in %s of those, "
                  "waited %s, uneven %s, missed %s, longest gap %s ms, longest work %s ms"
                  % (run, kind, frames, lively, moved, waited, uneven, missed, gap, work))


if __name__ == "__main__":
    main()
