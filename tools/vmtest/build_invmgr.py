#!/usr/bin/env python3
"""Builds InvMgr's Windows installer in the tiny10 VM, twice, and keeps it only if both match.

    python3 build_invmgr.py <InvMgrApp checkout> <invmgr-<version>.jar> <out folder on this machine>

It copies the checkout's Windows build files (tools/installers/build-windows.cmd, invmgr.iss,
cacerts.md, assets/icons/InvMgr.ico) and the jar into the share, starts the VM if it is off, and
runs build-windows.cmd through the guest agent into two fresh folders on C:. The two setups have to
be byte-identical: with Temurin and Inno Setup pinned, that is the proof the license check rests
on, since nothing on Linux can open a current Inno Setup file. The setup and the app folder it was
made from land in the out folder, with build.log. Last it runs the checkout's license check on
the setup, which stops the script on a failure: CLASSES names the compiled classes that match the
jar (default the checkout's target/classes), and INSTALLERS_RELEASE, when set, the release folder
whose source zips the check also proves. It shuts the VM down if it started it, also when a
build fails.

It will not start the VM unless this machine has the VM's memory free and 2 GiB more. Started
short of that on 2026-12-09 and 2026-12-10, Windows failed partway through its builds, once with
"Error performing inpage operation", and the second time both builds stopped early with exit code
0. A setup left on C: by an earlier run then looked like that night's build, so each run's folder
is now emptied first, and the script stops unless both runs made a setup.
"""
import hashlib
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

import vmdaemon
import winguest

HERE = Path(__file__).resolve().parent
STAGE = Path(winguest.SHARE) / "invmgr-build"
VMCTL = HERE / "vmctl.py"
HEADROOM_KIB = 2 * 1024 * 1024


def virsh(*args):
    vmdaemon.ensure()
    return subprocess.run(["virsh", "-c", "qemu:///session", *args],
                          check=True, capture_output=True, text=True).stdout.strip()


def ga(*argv):
    """Runs a program in Windows and returns its output; stops on a non-zero exit."""
    out = subprocess.run([sys.executable, str(VMCTL), "ga", *argv], env={**os.environ, "VM": "tiny10"},
                         capture_output=True, text=True).stdout
    code = re.search(r"\[exit (-?\d+)\]\s*$", out)
    if not code or code.group(1) != "0":
        sys.exit(f"Windows command failed: {' '.join(argv)}\n{out}")
    return out


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def memory_check():
    """Stops the script when this machine lacks the memory to run the VM without starving it."""
    vm_kib = int(re.search(r"Max memory:\s+(\d+) KiB", virsh("dominfo", "tiny10")).group(1))
    with open("/proc/meminfo") as meminfo:
        free_kib = int(re.search(r"MemAvailable:\s+(\d+) kB", meminfo.read()).group(1))
    if free_kib < vm_kib + HEADROOM_KIB:
        sys.exit(f"Not starting tiny10: {free_kib / 1048576:.1f} GiB of memory is free, and it needs "
                 f"{(vm_kib + HEADROOM_KIB) / 1048576:.1f} GiB. Try again when other jobs are done.")


def wait_for_guest():
    """Waits up to 4 minutes for Windows to answer through the guest agent after a start."""
    end = time.time() + 240
    while True:
        try:
            ga("cmd", "/c", "ver")
            break
        except SystemExit:
            if time.time() > end:
                raise
            time.sleep(5)


def build_twice(jar_name, version):
    """Runs build-windows.cmd twice in the VM, into emptied folders, and returns the two runs'
    output, the setup's hash, which both runs must have made alike, and the setup's file name."""
    log = []
    for run in ("one", "two"):
        # Emptied here as well as in build-windows.cmd, so a run that fails before its own
        # cleanup leaves no older setup behind to be hashed as if it were this one's.
        ga("cmd", "/c", rf"if exist C:\invmgr-out\{run} rmdir /s /q C:\invmgr-out\{run}")
        log.append(ga("cmd", "/c", rf"Z:\invmgr-build\repo\tools\installers\build-windows.cmd "
                                   rf"Z:\invmgr-build\{jar_name} {version} C:\invmgr-out\{run}"))
    setup = f"InvMgr-{version}-windows-x64-setup.exe"
    hashes = []
    for run, output in zip(("one", "two"), log):
        found = ga("powershell", "-NoProfile", "-Command",
                   rf"if (Test-Path C:\invmgr-out\{run}\{setup}) "
                   rf"{{ (Get-FileHash C:\invmgr-out\{run}\{setup}).Hash }}")
        # Split on whitespace: PowerShell's lines end in \r\n.
        digest = next((word for word in found.split() if re.fullmatch(r"[0-9A-F]{64}", word)), None)
        if not digest:
            sys.exit(f"Build {run} made no setup. Its output:\n{output}")
        hashes.append(digest)
    if hashes[0] != hashes[1]:
        sys.exit(f"The two builds differ: {hashes[0]} and {hashes[1]}\n" + "\n".join(log))
    # robocopy's exit codes below 8 all mean success; 1 is "files were copied". On 2026-12-10, with
    # the host short of memory, a first copy reported a failure while every file had arrived, and a
    # second found nothing left to copy, so one failure gets a second pass. A file that arrived
    # damaged is caught below for the setup, and by the license check for the app folder.
    copy = (r"robocopy C:\invmgr-out\one Z:\invmgr-build\result /E /NFL /NDL /NJH /NJS /NP"
            r" & if errorlevel 8 (exit 1) else (exit 0)")
    try:
        ga("cmd", "/c", copy)
    except SystemExit:
        ga("cmd", "/c", copy)
    return log, hashes, setup


def main():
    if len(sys.argv) != 4:
        sys.exit(__doc__.split("\n\n")[1])
    repo, jar, out = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), Path(sys.argv[3]).resolve()
    version = re.fullmatch(r"invmgr-(.+)\.jar", jar.name).group(1)
    if STAGE.exists():
        shutil.rmtree(STAGE)
    for rel in ("tools/installers/build-windows.cmd", "tools/installers/invmgr.iss",
                "tools/installers/cacerts.md", "assets/icons/InvMgr.ico"):
        (STAGE / "repo" / rel).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(repo / rel, STAGE / "repo" / rel)
    shutil.copy2(jar, STAGE / jar.name)
    started = virsh("domstate", "tiny10") != "running"
    if started:
        if virsh("list", "--name", "--state-running"):
            sys.exit("Another VM is running; one at a time")
        memory_check()
        virsh("start", "tiny10")
    try:
        if started:
            wait_for_guest()
        log, hashes, setup = build_twice(jar.name, version)
    finally:
        # A VM this script started is shut down however the build ended, so a failure cannot
        # leave it running with its memory held, which also keeps the next VM from starting.
        if started:
            virsh("shutdown", "tiny10")
    if out.exists():
        shutil.rmtree(out)
    shutil.copytree(STAGE / "result", out)
    (out / "build.log").write_text("\n".join(log) + f"\nboth builds: {hashes[0]}\n")
    if sha256(out / setup).upper() != hashes[0]:
        sys.exit("The setup changed on its way out of the VM")
    print(f"{out / setup}\nboth builds: {hashes[0].lower()}")
    check = [sys.executable, str(repo / "tools/licenses/check.py"), "windows", str(out / setup),
             "--classes", os.environ.get("CLASSES", str(repo / "target/classes")), "--repo", str(repo)]
    if os.environ.get("INSTALLERS_RELEASE"):
        check += ["--release", os.environ["INSTALLERS_RELEASE"], "--version", version]
    result = subprocess.run(check, capture_output=True, text=True)
    (out / "license-check.txt").write_text(result.stdout + result.stderr)
    if result.returncode != 0:
        sys.exit(f"License check FAILED; the whole report is {out / 'license-check.txt'}")
    print("License check passed" + (", sources included" if os.environ.get("INSTALLERS_RELEASE") else ""))


if __name__ == "__main__":
    main()
