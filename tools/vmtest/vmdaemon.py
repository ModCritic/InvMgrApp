#!/usr/bin/env python3
"""Runs libvirt's session daemon, virtqemud, in a systemd unit of its own, with a memory cap, a
process cap and the highest out-of-memory score, before any VM starts.

    python3 vmdaemon.py start|stop|status

Every VM a test starts is a child of virtqemud, and so are the helpers that run beside it (QEMU,
virtiofsd, virtlogd). Left to itself, the first virsh command starts virtqemud inside whatever
launched that command: a terminal, an editor, or an assistant program. A VM that then uses up the
machine's memory takes that program down with it, because systemd stops a whole unit when the
kernel kills one of its processes for lack of memory. Run in its own unit, the daemon and its VMs
are what the kernel stops instead.

Every script here that talks to libvirt calls ensure() first, so none of them can start the daemon
the old way. The unit holds one 16 GiB test VM with room to spare (VM_DAEMON_MAX, 18G by default),
inside a slice of its own capped a little higher (INVMGR_VM_SLICE_MAX, 20G), with no swap. The
scripts start only one VM at a time, so the cap is for one VM. The slice is the VMs' alone: build
jobs capped the same way run in a slice of their own, and sharing one meant a build that started
beside a running VM pushed the pair past the shared cap and the kernel stopped both.

A daemon already running in the unit is kept, and its cap raised if it is lower than this asks;
never lowered, since lowering it could stop a VM that is running. A daemon running anywhere else is
replaced when no VM is running under it, and left alone, with the reason printed, when one is.
"""
import os
import signal
import subprocess
import sys
import time

URI = "qemu:///session"
# The daemon's socket. A virsh command that finds no socket starts a daemon of its own, in its own
# caller's unit, which is the thing this file is for avoiding, so nothing here runs virsh unless a
# daemon is already listening.
SOCKET = os.path.join(os.environ.get("XDG_RUNTIME_DIR", f"/run/user/{os.getuid()}"), "libvirt",
                      "virtqemud-sock")
UNIT = "invmgr-virtqemud"
SLICE = "invmgr-vm.slice"
CAP = os.environ.get("VM_DAEMON_MAX", "18G")
SLICE_CAP = os.environ.get("INVMGR_VM_SLICE_MAX", "20G")
_ready = False


def size(text):
    """Bytes in a systemd size such as 18G or 512M; a plain number is bytes."""
    text = text.strip().upper()
    for suffix, power in (("K", 1), ("M", 2), ("G", 3), ("T", 4)):
        if text.endswith(suffix):
            return int(float(text[:-1]) * 1024 ** power)
    return int(text) if text.isdigit() else -1


def in_unit(cgroup):
    """Whether a process's /proc/<pid>/cgroup text puts it in the daemon's own unit, in the VMs'
    own slice. A daemon of the same name in another slice counts as outside, so it is replaced."""
    return any(line.rstrip().endswith(f"/{SLICE}/{UNIT}.service") for line in cgroup.splitlines())


def daemons():
    """Each virtqemud of this user, as (pid, its cgroup text)."""
    found = subprocess.run(["pgrep", "-u", str(os.getuid()), "-x", "virtqemud"],
                           capture_output=True, text=True).stdout.split()
    out = []
    for pid in found:
        try:
            with open(f"/proc/{pid}/cgroup") as f:
                out.append((int(pid), f.read()))
        except OSError:
            pass  # it ended between pgrep and the read
    return out


def running_vms():
    """Names of the VMs running now, asked of whichever daemon answers."""
    result = subprocess.run(["virsh", "-c", URI, "list", "--name"], capture_output=True, text=True)
    return [name for name in result.stdout.split() if name]


def systemctl(*args):
    return subprocess.run(["systemctl", "--user", *args], capture_output=True, text=True)


def raise_cap():
    """Raises the running unit's cap and the slice's to at least what this asks, never lower."""
    for unit, want in ((SLICE, SLICE_CAP), (UNIT + ".service", CAP)):
        now = systemctl("show", unit, "-p", "MemoryMax", "--value").stdout.strip()
        now_bytes = -1 if now in ("", "infinity") else size(now)
        if now == "infinity" or now_bytes >= size(want):
            continue
        systemctl("set-property", "--runtime", unit, f"MemoryMax={want}", "MemorySwapMax=0")


def start():
    """Starts the daemon in its unit and waits until it answers."""
    systemctl("set-property", "--runtime", SLICE, f"MemoryMax={SLICE_CAP}", "MemorySwapMax=0",
              "TasksMax=2048")
    systemctl("reset-failed", UNIT + ".service")
    result = subprocess.run(["systemd-run", "--user", "--quiet", f"--unit={UNIT}", f"--slice={SLICE[:-6]}",
                             "-p", f"MemoryMax={CAP}", "-p", "MemorySwapMax=0", "-p", "TasksMax=512",
                             "-p", "OOMScoreAdjust=1000", "/usr/bin/virtqemud"],
                            capture_output=True, text=True)
    if result.returncode != 0:
        sys.exit(f"could not start virtqemud in {UNIT}: {result.stderr.strip()}")
    end = time.time() + 15
    while not (os.path.exists(SOCKET) and any(in_unit(cgroup) for _, cgroup in daemons())):
        if time.time() > end:
            sys.exit(f"virtqemud started in {UNIT} but its socket did not appear within 15 s")
        time.sleep(0.2)
    if subprocess.run(["virsh", "-c", URI, "list", "--all"], capture_output=True).returncode != 0:
        sys.exit(f"virtqemud started in {UNIT} but does not answer")


def ensure():
    """Makes sure the daemon runs in its own capped unit; call before the first virsh command or
    libvirt connection. Cheap after the first call in a process."""
    global _ready
    if _ready:
        return
    found = daemons()
    outside = [(pid, cgroup) for pid, cgroup in found if not in_unit(cgroup)]
    if outside:
        vms = running_vms()
        if vms:
            where = outside[0][1].strip().rsplit("/", 1)[-1]
            sys.exit(f"libvirt's daemon is running outside its capped unit (in {where}), with "
                     f"{', '.join(vms)} running under it. Shut those down first; stopping the daemon "
                     "now would stop them too.")
        for pid, _ in outside:
            os.kill(pid, signal.SIGTERM)
        end = time.time() + 10
        while any(os.path.exists(f"/proc/{pid}") for pid, _ in outside):
            if time.time() > end:
                sys.exit("a stray virtqemud did not stop within 10 s")
            time.sleep(0.2)
        found = []
    if found:
        raise_cap()
    else:
        start()
    _ready = True


def main():
    command = sys.argv[1] if len(sys.argv) > 1 else ""
    if command == "start":
        ensure()
        group = systemctl("show", UNIT + ".service", "-p", "ControlGroup", "--value").stdout.strip()
        cap = systemctl("show", UNIT + ".service", "-p", "MemoryMax", "--value").stdout.strip()
        print(f"virtqemud running in {group}, memory cap {int(cap) / 1024 ** 3:.0f} GiB"
              if cap.isdigit() else f"virtqemud running in {group}, memory cap {cap}")
    elif command == "stop":
        if not daemons():
            print("not running")
            return
        vms = running_vms()
        if vms:
            sys.exit(f"not stopping: {', '.join(vms)} still running")
        systemctl("stop", UNIT + ".service")
        print("stopped")
    elif command == "status":
        found = daemons()
        if not found:
            print("not running")
        for pid, cgroup in found:
            print(f"{pid}: {'in its own unit' if in_unit(cgroup) else 'OUTSIDE its unit'}: "
                  f"{cgroup.strip().rsplit(':', 1)[-1]}")
    else:
        sys.exit(__doc__.split("\n\n")[1])


if __name__ == "__main__":
    main()
