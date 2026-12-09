#!/usr/bin/env python3
"""Tests Voice Command's desktop microphone in a Linux test VM, which has no microphone of its own.

    python3 mic_test.py <InvMgr jar> <recording.wav> [--vm debian-testing] [--memory 6]

The VM is not changed: a temporary copy, mic-<vm>, runs on a copy-on-write layer over its disk, with
no network card, and is deleted at the end. The app is the jar, run with a Linux JDK copied in
beside it, so the VM needs no Java of its own. Two stand-in microphones are made inside it:
- a PipeWire one: pw-loopback makes a speaker and a microphone joined inside PipeWire, so what
  pw-play plays into the speaker comes out of the microphone, which is made the default source;
- an ALSA one: the kernel's loopback sound card, snd-aloop, where what aplay plays into its device 1
  comes out of its device 0.
(The loopback card read through PipeWire gave pure silence on Debian testing, 2026-11-14, even to
ALSA's own arecord, which is why the PipeWire run has a microphone of its own.)

Three runs, each with the app fullscreen, Voice Command switched on in a fresh settings file, the
microphone button pressed through QEMU's virtual tablet, and the recording played into a stand-in:
- system-default: Settings names no microphone, so the app records PipeWire's default source,
  through ALSA's default device, as on most Linux desktops.
- direct: Settings names the loopback card's device 0, which the app opens through ALSA itself.
- unplugged: Settings names the loopback card's device 0 again, and once the app has looked up its
  microphones the card is taken away (its driver unbound, as when a USB microphone is pulled out),
  so the app has to record from the system's default instead.
Before each, a loop check records the same route with arecord while the recording plays, so a run
that hears nothing can be told apart: no sound reached that route, or the app missed it. Each run
saves screenshots of the button pressed and of Add Item 30 seconds later, and the app's output,
whose "found N microphone(s)" line says how long the lookup at launch took. MicCheck.java runs too,
timing Java Sound itself. Results go to share/runs/mic-<vm>-<date>/.

The JDK is the installer build's Temurin 17 for Linux, or TEMURIN_HOME. Start libvirt's daemon
under its memory cap first, with every VM shut off.
"""
import argparse
import array
import os
import re
import shutil
import subprocess
import sys
import time
import wave
from datetime import datetime
from pathlib import Path

import linux_round
import netwatch
import vmguest

TOOLS = Path(__file__).resolve().parent
SHARE = Path(vmguest.SHARE)
JDK = Path(os.environ.get("TEMURIN_HOME", Path.home() / "ClaudeWorkspace/InvMgr-build/temurin/jdk-17.0.21+9"))
BUTTON_BORDER = (0x55, 0x55, 0x55)
TOP_BAR = (0x25, 0x25, 0x25)
BAR_BORDER = (0x44, 0x44, 0x44)
SPEAKER, MICROPHONE = "invmgr-test-speaker", "invmgr-test-mic"


def as_root(command, timeout=120):
    return vmguest.run(linux_round.as_root(command), timeout=timeout)


def node_id(name):
    """The id wpctl's status gives the PipeWire node NAME, or None. pw-loopback's two ends are listed
    under Filters rather than Sinks and Sources, so the whole status is searched."""
    _, text = vmguest.run("wpctl status")
    found = re.search(rf"(\d+)\.\s+{re.escape(name)}\s", text)
    return found.group(1) if found else None


def microphone_button(shot):
    """Where to click the microphone button on a fullscreen InvMgr, or None while the window is not
    fullscreen yet. The top bar runs from the screen's top row to its #444 bottom border, and the
    button is the last thing on it, so the rightmost button border between the two is its right
    edge, and the rows that edge spans give its middle."""
    width, height = shot.size
    if shot.getpixel((width // 2, 0)) != TOP_BAR:
        return None
    bottom = next((y for y in range(height) if shot.getpixel((width // 2, y)) == BAR_BORDER), None)
    if bottom is None:
        return None
    edges = {}
    for y in range(bottom):
        right = max((x for x in range(width) if shot.getpixel((x, y)) == BUTTON_BORDER), default=None)
        if right is not None:
            edges.setdefault(right, []).append(y)
    if not edges:
        return None
    right = max(edges)
    rows = edges[right]
    return right - 13, (rows[0] + rows[-1]) // 2


def stop_app():
    """Stops the app, found by the program its process runs, the bundle's java, rather than by its
    command line, which any shell that merely mentions the jar would match too."""
    vmguest.run("for e in /proc/[0-9]*/exe; do case \"$(readlink $e)\" in */mic-bundle/jdk/bin/java) "
                "p=${e#/proc/}; kill ${p%/exe};; esac; done; sleep 2")


def loop_check(out, device, play, label):
    """Records from DEVICE with ALSA's own arecord while PLAY plays four seconds of the recording,
    and gives the loudest sample, out of 32767."""
    wav = out / f"{label}-loopcheck.wav"
    _, said = vmguest.run(f"(arecord -q -D {device} -f S16_LE -r 16000 -c 1 -d 6 {vmguest.guest_path(wav)} "
                          f"> /tmp/arecord.log 2>&1 &); sleep 1; timeout 4 {play} 2>&1; sleep 6; "
                          "cat /tmp/arecord.log", timeout=40)
    try:
        with wave.open(str(wav)) as w:
            samples = array.array("h", w.readframes(w.getnframes()))
        peak = max((abs(x) for x in samples), default=0)
    except (OSError, EOFError, wave.Error) as e:
        return f"{label} loop check from {device}: nothing recorded ({e}) {said.strip()}"
    return f"{label} loop check from {device}: loudest sample {peak} of 32767 {said.strip()}".rstrip()


def run(drv, label, out, bundle, chosen, play, before_press=None):
    """One run: starts the app with Voice Command on and CHOSEN as its microphone (blank for the
    system's default), runs BEFORE_PRESS once the app has looked up its microphones, presses the
    button, runs PLAY, which plays the recording into the stand-in microphone, and saves what the
    screen shows."""
    data = f"/tmp/mic-{label}"
    vmguest.run(f"rm -rf {data} && mkdir -p {data}/InvMgr && printf 'hideSystemBars=false\\nvoiceCommand=true\\n"
                f"voiceInput=%s\\n' '{chosen}' > {data}/InvMgr/settings.txt")
    handle = drv.start(["env", f"XDG_DATA_HOME={data}", f"{bundle}/jdk/bin/java", "-Dprism.forceGPU=true",
                        "-jar", f"{bundle}/invmgr.jar"], str(out / f"{label}.log"))
    end = time.time() + 120
    while not ("android false" in drv.log_text(handle) and drv.app_titles()):
        if time.time() > end:
            stop_app()
            return f"{label}: the app did not start; see {label}.log"
        time.sleep(1)
    time.sleep(2)
    drv.fill_screen()
    end = time.time() + 20
    while True:
        time.sleep(1)
        shot = drv.shot()
        button = microphone_button(shot)
        if button is not None or time.time() > end:
            break
    if button is None:
        shot.save(out / f"{label}-no-button.png")
        stop_app()
        return f"{label}: no fullscreen window with a lit microphone button; see {label}-no-button.png"
    if before_press is not None:
        end = time.time() + 60
        while "microphone(s)" not in drv.log_text(handle):
            if time.time() > end:
                stop_app()
                return f"{label}: the app never finished looking up its microphones; see {label}.log"
            time.sleep(1)
        before_press()
    drv.click(*button)
    vmguest.run(f"(setsid {play} > {data}/play.log 2>&1 &)")
    time.sleep(1)
    drv.shot().save(out / f"{label}-pressed.png")
    time.sleep(29)
    drv.shot().save(out / f"{label}-after-30s.png")
    stop_app()
    _, played = vmguest.run(f"cat {data}/play.log")
    if played.strip():
        (out / f"{label}-play.txt").write_text(played)
    time.sleep(2)
    found = [line for line in drv.log_text(handle).splitlines() if "microphone(s)" in line or "Voice Command" in line or "would not open" in line]
    return f"{label}: pressed at {button}; " + ("; ".join(found) or "no lookup line in the log")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("jar", type=Path)
    parser.add_argument("recording", type=Path)
    parser.add_argument("--vm", default="debian-testing")
    parser.add_argument("--memory", type=int, default=6, help="GiB of memory for the temporary VM")
    args = parser.parse_args()
    if linux_round.virsh("list", "--name", "--state-running"):
        sys.exit("a VM is already running; the microphone test runs only with every VM shut off")

    name = f"mic-{args.vm}"
    out = SHARE / "runs" / f"mic-{args.vm}-{datetime.now():%Y-%m-%d-%H%M}"
    out.mkdir(parents=True)
    out.chmod(0o777)
    bundle = SHARE / "downloads" / "mic-bundle"
    if bundle.exists():
        shutil.rmtree(bundle)
    bundle.mkdir(parents=True)
    subprocess.run(["cp", "-a", str(JDK), str(bundle / "jdk")], check=True)
    shutil.copyfile(args.jar, bundle / "invmgr.jar")
    shutil.copyfile(args.recording, bundle / "recording.wav")
    shutil.copyfile(TOOLS / "mic-test" / "MicCheck.java", bundle / "MicCheck.java")
    bundle_in_vm = vmguest.guest_path(bundle)
    vmguest.install_runner()

    xml = linux_round.virsh("dumpxml", args.vm)
    disk = re.search(r"<source file='([^']+\.qcow2)'", xml).group(1)
    nvram_source = re.search(r"<nvram[^>]*>([^<]+)</nvram>", xml).group(1)
    netwatch.WORK.mkdir(parents=True, exist_ok=True)
    overlay, nvram = netwatch.WORK / f"{name}.qcow2", netwatch.WORK / f"{name}_VARS.fd"
    for leftover in (overlay, nvram):
        leftover.unlink(missing_ok=True)
    subprocess.run(["qemu-img", "create", "-q", "-f", "qcow2", "-b", disk, "-F", "qcow2", str(overlay)], check=True)
    shutil.copyfile(nvram_source, nvram)

    os.environ["VM"] = name
    lines = [f"mic_test {datetime.now():%Y-%m-%d %H:%M}: {args.vm}, {args.jar.name}, {args.recording.name}"]
    try:
        netwatch.start(args.vm, netwatch.domain_xml(args.vm, overlay, nvram, None, args.memory, prefix="mic"), out)
        try:
            linux_round.log_in(name)
        except TimeoutError:
            import drive_vm as drv
            drv.shot().save(out / "login-failed.png")
            raise
        # GNOME opens its overview at login, and a window started under it stays a thumbnail.
        linux_round.vmctl(name, "key", "ESC")
        import drive_vm as drv
        rc, text = as_root("modprobe snd-aloop pcm_substreams=1 && cat /proc/asound/cards")
        card = re.search(r"^\s*(\d+)\s+\[Loopback", text, re.M)
        if rc != 0 or not card:
            sys.exit(f"the loopback card did not appear:\n{text}")
        card = card.group(1)
        lines.append(f"loopback sound card: {card}")
        time.sleep(5)
        _, text = vmguest.run(f"{bundle_in_vm}/jdk/bin/java {bundle_in_vm}/MicCheck.java", timeout=300)
        (out / "miccheck.txt").write_text(text)
        lines.extend("  " + line for line in text.splitlines()[:6])

        vmguest.run(f"(setsid pw-loopback --capture-props='media.class=Audio/Sink node.name={SPEAKER} "
                    f"node.description={SPEAKER}' --playback-props='media.class=Audio/Source "
                    f"node.name={MICROPHONE} node.description={MICROPHONE}' > /tmp/pw-loopback.log 2>&1 &)")
        time.sleep(3)
        mic = node_id(MICROPHONE)
        if mic is None:
            _, status = vmguest.run("wpctl status; cat /tmp/pw-loopback.log")
            (out / "wpctl-status.txt").write_text(status)
            sys.exit(f"PipeWire shows no {MICROPHONE}; see {out / 'wpctl-status.txt'}")
        vmguest.run(f"wpctl set-default {mic}")
        time.sleep(2)
        _, default = vmguest.run("wpctl inspect @DEFAULT_AUDIO_SOURCE@")
        lines.append("PipeWire's default source: " + ", ".join(re.findall(r'node\.name = "([^"]*)"', default)))
        play = f"pw-play --target {SPEAKER} {bundle_in_vm}/recording.wav"
        lines.append(loop_check(out, "default", play, "system-default"))
        lines.append(run(drv, "system-default", out, bundle_in_vm, "", play))

        play = f"aplay -q -D plughw:{card},1 {bundle_in_vm}/recording.wav"
        lines.append(loop_check(out, f"plughw:{card},0", play, "direct"))
        lines.append(run(drv, "direct", out, bundle_in_vm, f"Loopback [plughw:{card},0]", play))

        def unplug():
            _, cards = as_root("echo snd_aloop.0 > /sys/bus/platform/drivers/snd_aloop/unbind; cat /proc/asound/cards")
            lines.append("unplugged: " + ("the loopback card is gone" if "Loopback" not in cards
                                          else "the loopback card is still there:\n" + cards))
        play = f"pw-play --target {SPEAKER} {bundle_in_vm}/recording.wav"
        lines.append(run(drv, "unplugged", out, bundle_in_vm, f"Loopback [plughw:{card},0]", play, unplug))
        netwatch.stop(name)
    finally:
        if name in linux_round.virsh("list", "--name").split():
            linux_round.virsh("destroy", name)
        overlay.unlink(missing_ok=True)
        nvram.unlink(missing_ok=True)
        shutil.rmtree(bundle, ignore_errors=True)
    (out / "report.txt").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    print(f"\nAll of it is in {out}")


if __name__ == "__main__":
    main()
