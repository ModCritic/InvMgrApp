#!/usr/bin/env python3
"""Watches everything a program sends over the network, in a Linux test VM, to show that it sends
nothing.

    python3 netwatch.py <bundle folder> '<command>' [--vm fedora-45] [--boots 3] [--runs 2] [--idle 180]
                        [--memory 6] [--install '<packages>']

The bundle folder is copied into the VM's shared folder, and the command runs inside the copy as
its own user, netprobe (uid 1500), under strace, once per run, on each of several boots of the VM.
The VM is not changed: this runs a temporary VM, netwatch-<vm>, on a copy-on-write layer over the
VM's disk, which is deleted at the end, so the VM itself keeps no network card. The temporary VM
gets --memory GiB (6 unless told otherwise), whatever the VM itself is given. --install names
packages to install with strace on the first networked boot, such as a virtual screen for a
program with a window. The command finds the run folder's path inside the VM in NETWATCH_OUT and
its run's name in NETWATCH_LABEL, so it can leave files there, a screenshot say.

How the network is watched and fenced:
- QEMU's user-mode network gives the VM the internet and nothing else on its own side: a private
  10.0.2.0/24 with QEMU's DNS relay at 10.0.2.3. QEMU writes every packet the VM sends or receives
  to a capture file on the host (its filter-dump).
- Inside the VM, linux-guest/netwatch.nft drops and logs anything bound for a local network or the
  host, and counts every packet netprobe sends, before the drop. It is installed while the VM has
  no network card at all, and NetworkManager is made to need it, so if it ever fails to load the
  VM stays offline.
- strace records every network call the command and its threads make, sent or not.

Before the first run of each boot the VM sits idle for a while, so the operating system's own
traffic is on record. The report, report.txt in the run folder, gives for each run the network
calls strace saw, netprobe's packet count, and every conversation the capture holds while the
command ran, beside what the idle VM did.

Results go to share/runs/netwatch-<date>/ under LINUX_VM_SHARE (see vmguest.py). The test
account's password comes from the same file linux_round.py reads.
"""
import argparse
import json
import re
import shutil
import struct
import subprocess
import sys
import time
from collections import Counter
from datetime import datetime
from pathlib import Path

import linux_round
import vmguest

TOOLS = Path(__file__).resolve().parent
SHARE = Path(vmguest.SHARE)
WORK = Path.home() / "ClaudeWorkspace/LinuxVMs/netwatch"
PROBE_UID = 1500


def virsh(*args):
    return linux_round.virsh(*args)


def domain_xml(vm, overlay, nvram, pcap, memory_gib, prefix="netwatch"):
    """The VM's own definition, renamed <prefix>-<vm>, on the overlay disk and its own firmware
    variables, with memory_gib of memory and a user-mode network card whose packets QEMU writes to
    pcap; or no card when pcap is None."""
    xml = virsh("dumpxml", vm)
    xml = re.sub(r"<name>[^<]*</name>", f"<name>{prefix}-{vm}</name>", xml, count=1)
    kib = memory_gib * 1024 * 1024
    xml = re.sub(r"<memory[^>]*>[^<]*</memory>", f"<memory unit='KiB'>{kib}</memory>", xml, count=1)
    xml = re.sub(r"<currentMemory[^>]*>[^<]*</currentMemory>",
                 f"<currentMemory unit='KiB'>{kib}</currentMemory>", xml, count=1)
    xml = re.sub(r"\s*<uuid>[^<]*</uuid>", "", xml, count=1)
    xml = re.sub(r"(<disk type='file' device='disk'>.*?<source file=')[^']*(')",
                 lambda m: m.group(1) + str(overlay) + m.group(2), xml, count=1, flags=re.S)
    xml = re.sub(r"(<nvram[^>]*>)[^<]*(</nvram>)", lambda m: m.group(1) + str(nvram) + m.group(2), xml)
    xml = re.sub(r"\s*<interface .*?</interface>", "", xml, flags=re.S)
    if pcap is not None:
        xml = xml.replace("<domain type='kvm'>",
                          "<domain type='kvm' xmlns:qemu='http://libvirt.org/schemas/domain/qemu/1.0'>", 1)
        xml = xml.replace("</devices>", "<interface type='user'><model type='virtio'/></interface></devices>", 1)
        xml = xml.replace("</domain>", "<qemu:commandline><qemu:arg value='-object'/>"
                          f"<qemu:arg value='filter-dump,id=netwatchdump,netdev=hostnet0,file={pcap}'/>"
                          "</qemu:commandline></domain>", 1)
    return xml


def start(vm, xml, out):
    path = out / f"domain-{int(time.time())}.xml"
    path.write_text(xml)
    virsh("create", str(path))


def stop(name):
    """Shuts the temporary VM down, which also removes it, or pulls the plug after 3 minutes."""
    virsh("shutdown", name)
    end = time.time() + 180
    while name in virsh("list", "--name").split():
        if time.time() > end:
            virsh("destroy", name)
            return
        time.sleep(3)


def as_root(command, timeout=300):
    rc, text = vmguest.run(linux_round.as_root(command), timeout=timeout)
    return rc, text


def setup_offline(vm, name, overlay, nvram, out, memory_gib):
    """First boot, with no network card: installs the firewall and the test user."""
    start(vm, domain_xml(vm, overlay, nvram, None, memory_gib), out)
    linux_round.log_in(name)
    rc, text = as_root(f"sh {vmguest.GUEST_SHARE}/runner/netwatch-setup.sh")
    (out / "setup.txt").write_text(text)
    if rc != 0 or "firewall loaded" not in text or "NetworkManager requires it" not in text:
        stop(name)
        sys.exit(f"the firewall did not go in; see {out / 'setup.txt'}")
    stop(name)


def check_fence(out, boot):
    """Before anything else on a networked boot: the firewall is loaded and the VM is on QEMU's
    private network. Stops the test if not."""
    rc, text = as_root("nft list table inet netwatch; ip -4 addr show scope global")
    (out / f"boot{boot}-fence.txt").write_text(text)
    if "probe_packets" not in text or "10.0.2." not in text:
        sys.exit(f"boot {boot}: the firewall or QEMU's network is not as expected; see boot{boot}-fence.txt")


def send_marker(boot):
    """Has the VM send one UDP packet carrying this machine's clock, to 203.0.113.1, an address
    kept for documentation that nothing answers. QEMU stamps captured packets with its own clock,
    which need not be the host's (on 2026-11-11 it ran exactly the host's time zone ahead), so the
    report measures the difference from these instead of assuming it."""
    host = time.time()
    as_root(f"bash -c 'echo netwatch-mark-{boot}-{host:.3f} > /dev/udp/203.0.113.1/9'")
    return host


def clock_offset(packets):
    """How far the capture's clock is from the host's, from the marker packets."""
    found = []
    for when, frame in packets:
        mark = re.search(rb"netwatch-mark-\d+-(\d+\.\d+)", frame)
        if mark:
            found.append(when - float(mark.group(1)))
    if not found:
        sys.exit("no marker packet in the capture, so its times cannot be matched to the runs")
    return sum(found) / len(found), found


def probe_packets():
    rc, text = as_root("nft list counter inet netwatch probe_packets")
    found = re.search(r"packets (\d+) bytes (\d+)", text)
    return (int(found.group(1)), int(found.group(2))) if found else (None, None)


def run_once(command, bundle_in_vm, out, label):
    """One run of the command as netprobe under strace, with its start and end in host time."""
    before = probe_packets()
    trace = f"/tmp/netwatch-{label}.strace"
    start_s = time.time()
    rc, text = as_root(f"cd {bundle_in_vm} && runuser -u netprobe -- env NETWATCH_OUT={vmguest.guest_path(out)} "
                       f"NETWATCH_LABEL={label} strace -f -e trace=%network -o {trace} {command}", timeout=900)
    end_s = time.time()
    after = probe_packets()
    _, strace_text = as_root(f"cat {trace}")
    (out / f"{label}-output.txt").write_text(text)
    (out / f"{label}.strace").write_text(strace_text)
    calls = [line for line in strace_text.splitlines() if line.strip()]
    return {"label": label, "start": start_s, "end": end_s, "rc": rc, "calls": calls,
            "packets": None if None in (before[0], after[0]) else after[0] - before[0]}


def read_pcap(path):
    """Every packet in a classic pcap file as (time, ethernet frame)."""
    data = path.read_bytes()
    if len(data) < 24:
        return []
    magic = struct.unpack("<I", data[:4])[0]
    endian = "<" if magic in (0xA1B2C3D4, 0xA1B23C4D) else ">"
    nano = magic in (0xA1B23C4D, 0x4D3CB2A1)
    packets, at = [], 24
    while at + 16 <= len(data):
        sec, frac, caught, _ = struct.unpack(endian + "IIII", data[at:at + 16])
        at += 16
        packets.append((sec + frac / (1e9 if nano else 1e6), data[at:at + caught]))
        at += caught
    return packets


def dns_name(payload):
    """The name asked for in a DNS query, or None."""
    try:
        if len(payload) < 12 or payload[2] & 0x80:
            return None
        labels, at = [], 12
        while payload[at]:
            labels.append(payload[at + 1:at + 1 + payload[at]].decode("ascii", "replace"))
            at += 1 + payload[at]
        return ".".join(labels)
    except IndexError:
        return None


def describe(frame):
    """One line for a packet the VM sent: protocol, destination and, for DNS, the name asked
    for. None for a packet coming in, or one that is not IP."""
    if len(frame) < 14:
        return None
    kind = struct.unpack(">H", frame[12:14])[0]
    if kind == 0x0800 and len(frame) >= 34:
        ip = frame[14:]
        source, dest = ip[12:16], ip[16:20]
        if source[:3] != bytes([10, 0, 2]) or source[3] in (2, 3):
            return None
        proto, header = ip[9], (ip[0] & 0x0F) * 4
        dest_text = ".".join(map(str, dest))
    elif kind == 0x86DD and len(frame) >= 54:
        ip = frame[14:]
        proto, header = ip[6], 40
        dest_text = ":".join(f"{ip[24 + i]:02x}{ip[25 + i]:02x}" for i in range(0, 16, 2))
        if ip[8:10] in (b"\xfe\xc0",) and ip[22:24] in (b"\x00\x02", b"\x00\x03"):
            return None
    else:
        return None
    body = ip[header:]
    if proto in (6, 17) and len(body) >= 4:
        port = struct.unpack(">H", body[2:4])[0]
        name = dns_name(body[8:]) if proto == 17 and port == 53 else None
        return f"{'tcp' if proto == 6 else 'udp'} {dest_text}:{port}" + (f" asking for {name}" if name else "")
    return f"protocol {proto} to {dest_text}"


def families(calls):
    """strace's network calls in three piles: the lines naming an internet address family
    (AF_INET or AF_INET6), the lines naming a local one (AF_UNIX: a window system, a message bus),
    and the rest, which name none (a send on a socket opened earlier, say)."""
    internet = [c for c in calls if "AF_INET" in c]
    local = [c for c in calls if "AF_UNIX" in c]
    return internet, local, len(calls) - len(internet) - len(local)


def summarize(packets, start_s, end_s):
    seen = Counter(line for when, frame in packets if start_s <= when <= end_s
                   for line in [describe(frame)] if line)
    return [f"    {count:5d} x {line}" for line, count in seen.most_common()]


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("bundle", type=Path)
    parser.add_argument("command")
    parser.add_argument("--vm", default="fedora-45")
    parser.add_argument("--boots", type=int, default=3)
    parser.add_argument("--runs", type=int, default=2)
    parser.add_argument("--idle", type=int, default=180, help="seconds of idle VM before each boot's runs")
    parser.add_argument("--memory", type=int, default=6, help="GiB of memory for the temporary VM")
    parser.add_argument("--install", default="", help="more packages to install with strace")
    args = parser.parse_args()
    if virsh("list", "--name", "--state-running"):
        sys.exit("a VM is already running; netwatch runs only with every VM shut off")
    name = f"netwatch-{args.vm}"
    out = SHARE / "runs" / f"netwatch-{datetime.now():%Y-%m-%d-%H%M}"
    out.mkdir(parents=True)
    out.chmod(0o777)
    bundle = SHARE / "downloads" / "netwatch-bundle"
    if bundle.exists():
        shutil.rmtree(bundle)
    shutil.copytree(args.bundle, bundle)
    bundle_in_vm = vmguest.guest_path(bundle)
    vmguest.install_runner()

    WORK.mkdir(parents=True, exist_ok=True)
    disk = re.search(r"<source file='([^']+\.qcow2)'", virsh("dumpxml", args.vm)).group(1)
    nvram_source = re.search(r"<nvram[^>]*>([^<]+)</nvram>", virsh("dumpxml", args.vm)).group(1)
    overlay, nvram, pcap = WORK / f"{name}.qcow2", WORK / f"{name}_VARS.fd", out / "capture.pcap"
    for leftover in (overlay, nvram):
        leftover.unlink(missing_ok=True)
    subprocess.run(["qemu-img", "create", "-q", "-f", "qcow2", "-b", disk, "-F", "qcow2", str(overlay)], check=True)
    shutil.copyfile(nvram_source, nvram)

    runs, idles, markers = [], [], []
    try:
        setup_offline(args.vm, name, overlay, nvram, out, args.memory)
        start(args.vm, domain_xml(args.vm, overlay, nvram, pcap, args.memory), out)
        for boot in range(1, args.boots + 1):
            linux_round.log_in(name)
            check_fence(out, boot)
            markers.append(send_marker(boot))
            if boot == 1:
                rc, text = as_root(f"dnf install -y strace {args.install}", timeout=900)
                (out / "strace-install.txt").write_text(text)
                if rc != 0:
                    sys.exit(f"strace or {args.install} would not install; see {out / 'strace-install.txt'}")
            idle_start = time.time()
            time.sleep(args.idle)
            idles.append((boot, idle_start, time.time()))
            for run in range(1, args.runs + 1):
                runs.append(run_once(args.command, bundle_in_vm, out, f"boot{boot}-run{run}"))
            _, kernel = as_root("journalctl -k -b --no-pager | grep netwatch || true")
            (out / f"boot{boot}-firewall-log.txt").write_text(kernel)
            if boot < args.boots:
                virsh("reboot", name)
                time.sleep(20)
        stop(name)
    finally:
        if name in virsh("list", "--name").split():
            virsh("destroy", name)
        overlay.unlink(missing_ok=True)
        nvram.unlink(missing_ok=True)

    (out / "times.json").write_text(json.dumps({"idles": idles, "runs": runs, "markers": markers}, indent=1))
    packets = read_pcap(pcap)
    offset, each = clock_offset(packets)
    packets = [(when - offset, frame) for when, frame in packets]
    probe_logged = sum(text.count("netwatch probe") for text in
                       (f.read_text() for f in sorted(out.glob("boot*-firewall-log.txt"))))
    lines = [f"netwatch {datetime.now():%Y-%m-%d %H:%M}: {args.vm}, command: {args.command}",
             f"{len(packets)} packets captured in all; the capture's clock was {offset:+.3f} s from"
             f" the host's ({len(each)} markers, spread {max(each) - min(each):.3f} s)",
             f"packets the firewall logged as netprobe's, on every boot: {probe_logged}", ""]
    for boot, idle_start, idle_end in idles:
        lines.append(f"boot {boot}, idle for {idle_end - idle_start:.0f} s before the runs, the VM sent:")
        lines.extend(summarize(packets, idle_start, idle_end) or ["    nothing"])
    lines.append("")
    for run in runs:
        network_calls = [c for c in run["calls"] if not c.startswith("+++") and "exited with" not in c]
        internet, local, other = families(network_calls)
        lines.append(f"{run['label']}: exit {run['rc']}, {run['end'] - run['start']:.1f} s, "
                     f"network calls by the command: {len(network_calls)} ({len(internet)} naming an "
                     f"internet address family, {len(local)} a local one, {other} neither), packets sent "
                     f"as netprobe: {run['packets']}")
        lines.extend(f"    strace, internet: {c}" for c in internet[:20])
        lines.extend(f"    strace: {c}" for c in [c for c in network_calls if c not in internet][:5])
        lines.append("  while it ran, the whole VM sent:")
        lines.extend(summarize(packets, run["start"], run["end"]) or ["    nothing"])
    (out / "report.txt").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    print(f"\nAll of it is in {out}")


if __name__ == "__main__":
    main()
