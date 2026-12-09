#!/usr/bin/env python3
"""Runs InvMgr where nothing can leave this machine, and fails if anything in it tried to.

    sealed.py app [--jar JAR] [--java JDK] [--recording WAV] [--onnxruntime LIBRARY] [--keep]
    sealed.py selftest [--java JDK] [--keep]

The seal is a set of Linux namespaces, made without root by `unshare`, and set up by inside.sh:

- Its own network. Loopback is the only interface and every route leads into it, so no packet can
  reach another machine, the local network included. nftables (watch.nft) notes the destination
  of every packet bound for a real address before the kernel drops it.
- Name lookups go only to stand-ins (listen.py): a DNS server on loopback that notes each name and
  answers with a loopback address, so a program that looked a name up goes on to connect, and
  listeners on ports 80 and 443 note that too; and in place of systemd-resolved's and nscd's
  sockets, through which a program can look a name up without DNS.
- Its own view of the files. Everything is read-only except empty throwaway folders put over the
  home folder, /tmp, /var/tmp, /dev/shm and /run, so the real home folder, the app's real data,
  the desktop's sockets and any mounted drive are out of reach, and every file anything writes
  lands where this script lists it afterwards.
- Its own process list, so nothing started inside outlives the run.

It fails on any name lookup, any connection to a stand-in, any packet bound for a real address,
anything still running after the command, and any file written that EXPECTED does not account for.
Connections to the desktop's message buses are listed for information only.

`app` runs feature_test.py against the desktop jar on a virtual screen inside the seal, then Voice
Command with a recording in place of the microphone (app_inside.py), using Temurin 17, the Java
the installers ship. `--onnxruntime` first swaps another build of ONNX Runtime, the library Voice
Command's speech recognizer runs on, into a copy of the jar, and has Moonshine, the recognizer, ask
for that build's version of its functions (asking_for): a quick look at a new release of it before
building the recognizer against it, and the run that shows the test fails on one that contacts its
maker. It needs objdump, from binutils. `selftest` runs Canary.java once
for each kind of contact, and passes only if each is caught, and nothing is when the canary does
nothing.

Exit status: 0 nothing found; 1 something found (listed); 2 the seal could not be set up; 3 the run
itself failed (the feature test, or Voice Command never loading its model), so it proved less.
Every run gets a folder under ~/ClaudeWorkspace/InvMgr-build/sealed/ (SEALED_RUNS changes that)
with report.txt. The throwaway folders are deleted when nothing was found, unless --keep.
Needs unprivileged user namespaces, util-linux 2.38 or later, iproute2 and nftables; `app` also
needs Xvfb, Pillow and python-xlib (SEALED_PYLIB, the folder holding Xlib/).
"""
import argparse
import fnmatch
import glob
import hashlib
import json
import os
import pwd
import shutil
import socket
import subprocess
import sys
import time
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
BUILD = os.path.expanduser("~/ClaudeWorkspace/InvMgr-build")
RUNS = os.environ.get("SEALED_RUNS") or os.path.join(BUILD, "sealed")
DEFAULT_JAVA = os.path.join(BUILD, "temurin/jdk-17.0.21+9")
DEFAULT_RECORDING = os.path.expanduser("~/ClaudeWorkspace/InvMgr-asr-test/audio/kitchenset_phone.wav")
DEFAULT_PYLIB = (glob.glob(os.path.expanduser("~/ClaudeWorkspace/LinuxVMs/tools/.venv/lib/python3*/site-packages"))
                 or [""])[0]
THROWAWAY = ("home", "tmp", "vartmp", "shm", "run")
SETUP = {90: "the file system view", 91: "the network", 92: "nftables", 93: "the stand-ins"}
ONNXRUNTIME_IN_JAR = "com/modcritic/invmgr/voice/linux-x64/"

# Files a run may leave in the throwaway folders, as patterns on their path under sealed/, each with
# why it is expected. Anything else fails the run. A pattern names a file, or an empty folder.
JAVA_VM = [
    ("tmp/hsperfdata_*", "the Java VM's performance counters: a file per running VM, removed when "
                         "it exits, in a folder that stays"),
]
EXPECTED = {
    "selftest": JAVA_VM,
    "app": JAVA_VM + [
        ("home/.local/share/InvMgr/*", "the app's own data: the room, settings, backups, and Voice "
                                       "Command's speech recognizer, unpacked from the jar"),
        ("tmp/.X11-unix", "the virtual screen this test starts"),
        ("tmp/.X11-unix/X99", "the virtual screen this test starts"),
        ("tmp/.X99-lock", "the virtual screen this test starts"),
        # The three below were read on the first run, 2026-11-27, and are libraries the app runs
        # on keeping their own local caches.
        ("home/.openjfx/cache/*", "JavaFX's native libraries, unpacked from the jar because Java "
                                  "cannot load one from inside a jar; byte for byte the jar's"),
        ("home/.cache/mesa_shader_cache/*", "Mesa, the OpenGL library that draws the 3D view, "
                                            "keeping the shaders it compiled"),
        ("run/user/*/dconf/user", "dconf, the desktop settings store GTK reads, keeping its "
                                  "two-byte change marker"),
        # Written by GTK's file dialog, read once the feature test reached Save, Load and Export.
        # They come from this computer's GTK, not from the app, so another Linux may add its own.
        ("home/.local/share/recently-used.xbel", "GTK's list of recently used files, to which its "
                                                 "file dialog adds each file saved, opened or exported"),
        ("home/.config/gtk-3.0", "an empty folder GTK's file dialog makes for its bookmarks"),
        ("home/.cache/glycin/*", "glycin, the library GTK loads the file dialog's icons through, "
                                 "making an empty font cache folder for its SVG loader"),
    ],
}

CANARIES = {
    "nothing": set(),
    "lookup": {"lookup"},
    "connect-name": {"lookup", "connection"},
    "connect-ip": {"packet"},
    "udp-ip": {"packet"},
    "connect-ipv6": {"packet"},
    "file-home": {"file"},
    "file-tmp": {"file"},
    "resolver-socket": {"lookup"},
    "bus": set(),
    "linger": {"still running"},
}


def unavailable():
    for tool in ("unshare", "ip", "nft", "ps"):
        if not shutil.which(tool):
            return f"{tool} is not installed"
    if subprocess.run(["unshare", "--user", "--map-root-user", "--net", "--mount", "true"],
                      capture_output=True).returncode:
        return "unprivileged user namespaces are turned off"
    return None


def new_run(parent, name):
    run = os.path.join(parent, name)
    os.makedirs(os.path.join(run, "net"))
    os.makedirs(os.path.join(run, "results"))
    for folder in THROWAWAY:
        os.makedirs(os.path.join(run, "sealed", folder))
    os.chmod(os.path.join(run, "sealed", "tmp"), 0o1777)
    os.chmod(os.path.join(run, "sealed", "vartmp"), 0o1777)
    runtime = os.path.join(run, "sealed", "run", "user", str(os.getuid()))
    os.makedirs(runtime, mode=0o700)
    net = os.path.join(run, "net")
    with open(os.path.join(net, "resolv.conf"), "w") as f:
        f.write("nameserver 127.0.0.1\n")
    # The machine's own name answers locally, as nss-myhostname answers it outside the seal.
    with open(os.path.join(net, "hosts"), "w") as f:
        f.write(f"127.0.0.1 localhost\n::1 localhost\n127.0.1.1 {socket.gethostname()}\n")
    with open(os.path.join(net, "nsswitch.conf"), "w") as f:
        f.write("passwd: files\ngroup: files\nshadow: files\nhosts: files dns\n")
    return run


def seal(run, reads, command, env, linger):
    """Runs command in the seal; reads maps a name to a path it may read at /mnt/read/<name>."""
    with open(os.path.join(run, "read.list"), "w") as f:
        for name, path in reads.items():
            f.write(f"{name}\t{os.path.abspath(path)}\n")
    user = pwd.getpwuid(os.getuid())
    base = {"PATH": "/usr/local/bin:/usr/bin:/bin", "HOME": user.pw_dir, "USER": user.pw_name,
            "LOGNAME": user.pw_name, "LANG": os.environ.get("LANG", "C.UTF-8"),
            "XDG_RUNTIME_DIR": f"/run/user/{os.getuid()}",
            "DBUS_SESSION_BUS_ADDRESS": f"unix:path=/run/user/{os.getuid()}/bus",
            "PYTHONDONTWRITEBYTECODE": "1"}
    base.update(env)
    return subprocess.run(
        ["unshare", "--user", "--map-root-user", "--net", "--mount", "--pid", "--fork", "--mount-proc",
         "sh", os.path.join(HERE, "inside.sh"), HERE, run, str(os.getuid()), str(os.getgid()),
         user.pw_dir, str(linger)] + command, env=base, capture_output=True, text=True).returncode


def leaves(top):
    """Every file, and every empty folder, under top, as paths relative to top."""
    found = []
    for folder, dirs, files in os.walk(top):
        for name in files:
            found.append(os.path.relpath(os.path.join(folder, name), top))
        for name in dirs:
            path = os.path.join(folder, name)
            if os.path.islink(path):
                found.append(os.path.relpath(path, top))
        if not dirs and not files and folder != top:
            found.append(os.path.relpath(folder, top))
    return sorted(found)


def nft_elements(path):
    """The destinations in watch.nft's four sets, as text."""
    try:
        with open(path) as f:
            listing = json.load(f)["nftables"]
    except (OSError, ValueError, KeyError):
        return None
    found = []
    for entry in listing:
        for element in entry.get("set", {}).get("elem", []):
            value = element["elem"]["val"] if isinstance(element, dict) and "elem" in element else element
            parts = value["concat"] if isinstance(value, dict) and "concat" in value else [value]
            found.append(" ".join(str(p) for p in parts))
    return found


def judge(run, mode):
    """(findings, information, accounted files): each finding is (kind, text)."""
    net = os.path.join(run, "net")
    events = []
    log = os.path.join(net, "log.jsonl")
    if os.path.exists(log):
        events = [json.loads(line) for line in open(log) if line.strip()]
    findings, information = [], []
    for e in events:
        if e["kind"] == "dns":
            findings.append(("lookup", f"looked up {e['name']} (record type {e['qtype']}, over {e['via']})"))
        elif e["kind"] == "lookup-socket":
            findings.append(("lookup", f"connected to {e['path']}, a resolver's socket"))
        elif e["kind"] == "tcp":
            detail = e.get("tls_server_name") or e.get("host") or e.get("request") or f"{e['bytes']} bytes"
            findings.append(("connection", f"connected to port {e['port']} after a lookup: {detail}"))
        elif e["kind"] == "bus":
            information.append(f"connected to {e['path']}, a message bus stand-in that hung up")
    destinations = nft_elements(os.path.join(net, "nft.json"))
    if destinations is None:
        findings.append(("packet", "nftables' record of packets is missing, so packets were not checked"))
    for d in destinations or []:
        findings.append(("packet", f"sent a packet toward {d}"))
    processes = os.path.join(net, "processes.txt")
    if not os.path.exists(processes):
        findings.append(("still running", "the list of running programs is missing, so it was not checked"))
    else:
        stand_ins_pid = open(os.path.join(net, "stand-ins.pid")).read().strip()
        for line in open(processes):
            pid, _, command = line.strip().partition(" ")
            if pid and pid not in ("1", stand_ins_pid) and not command.startswith("ps "):
                findings.append(("still running", "still running after the command ended: " + line.strip()))
    sealed = os.path.join(run, "sealed")
    stand_ins = {"run/systemd/resolve/io.systemd.Resolve", "run/nscd/socket",
                 f"run/user/{os.getuid()}/bus", "run/dbus/system_bus_socket"}
    accounted = {}
    for path in leaves(sealed):
        if path in stand_ins or path in THROWAWAY:
            continue
        reason = next((r for p, r in EXPECTED[mode] if fnmatch.fnmatchcase(path, p)), None)
        if reason is None:
            findings.append(("file", f"wrote {path}"))
        else:
            accounted.setdefault(reason, []).append(path)
    return findings, information, accounted


def report(run, title, rc, findings, information, accounted, notes=()):
    lines = [title, f"run folder: {run}", f"command's exit status: {rc}"]
    lines += list(notes)
    lines.append("FOUND:" if findings else "nothing found: no lookup, connection, packet, leftover "
                                           "process or unexpected file")
    lines += [f"  {kind}: {text}" for kind, text in findings]
    if information:
        lines.append("for information:")
        lines += [f"  {text}" + (f" ({information.count(text)} times)" if information.count(text) > 1 else "")
                  for text in sorted(set(information))]
    if accounted:
        lines.append("files left in the throwaway folders, all expected:")
        for reason, paths in accounted.items():
            lines.append(f"  {len(paths)}, {reason}")
    text = "\n".join(lines) + "\n"
    with open(os.path.join(run, "report.txt"), "w") as f:
        f.write(text)
    return text


def tidy(run, keep, found):
    if not keep and not found:
        shutil.rmtree(os.path.join(run, "sealed"))
        for jar in glob.glob(os.path.join(run, "*.jar")):
            os.remove(jar)


def elf_hash(name):
    """The hash an ELF file stores beside each symbol version name (the System V ELF hash)."""
    h = 0
    for c in name.encode():
        h = (h << 4) + c
        g = h & 0xF0000000
        if g:
            h ^= g >> 24
        h &= ~g & 0xFFFFFFFF
    return h


def objdump_versions(path, heading):
    """The version names under one heading of `objdump -p`: "Version definitions" (what a library
    offers) or "Version References" (what it asks of others)."""
    text = subprocess.run(["objdump", "-p", path], capture_output=True, text=True, check=True).stdout
    section = text.split(heading + ":", 1)[1].split("\n\n", 1)[0] if heading + ":" in text else ""
    return [line.split()[-1] for line in section.splitlines() if line.split() and line.split()[-1].startswith("VERS_")]


def asking_for(moonshine, own, offered):
    """libmoonshine.so changed to ask ONNX Runtime for its functions under the version name the
    other library offers instead of its own: the name and its hash, rewritten in place. That
    stands in for building Moonshine again against that library, which only works because
    Moonshine uses ONNX Runtime's C functions, whose meaning a version name does not change."""
    if own == offered:
        return moonshine
    if len(own) != len(offered):
        sys.exit(f"STOPPED: {own} and {offered} differ in length, so they cannot be swapped in place")
    for old, new in ((own.encode(), offered.encode()),
                     (elf_hash(own).to_bytes(4, "little"), elf_hash(offered).to_bytes(4, "little"))):
        if moonshine.count(old) != 1:
            sys.exit(f"STOPPED: libmoonshine.so holds {old!r} {moonshine.count(old)} times, not once")
        moonshine = moonshine.replace(old, new)
    return moonshine


def with_onnxruntime(jar, library, out):
    """A copy of jar whose Linux speech recognizer loads library as its ONNX Runtime."""
    data = open(library, "rb").read()
    offered = objdump_versions(library, "Version definitions")
    with zipfile.ZipFile(jar) as source, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as copy:
        moonshine = source.read(ONNXRUNTIME_IN_JAR + "libmoonshine.so")
        with open(out + ".moonshine", "wb") as f:
            f.write(moonshine)
        own = objdump_versions(out + ".moonshine", "Version References")
        os.remove(out + ".moonshine")
        if len(own) != 1 or len(offered) != 1:
            sys.exit(f"STOPPED: expected one ONNX Runtime version name each, found {own} and {offered}")
        replaced = {"libonnxruntime.so.1": data, "libmoonshine.so": asking_for(moonshine, own[0], offered[0])}
        for item in source.infolist():
            content = source.read(item.filename)
            name = item.filename[len(ONNXRUNTIME_IN_JAR):] if item.filename.startswith(ONNXRUNTIME_IN_JAR) else None
            if name in replaced:
                content = replaced[name]
            elif name == "files.txt":
                lines = []
                for line in content.decode().splitlines():
                    listed = line.split(" ", 1)[0]
                    if listed in replaced:
                        new = replaced[listed]
                        line = f"{listed} {hashlib.sha256(new).hexdigest()} {len(new)}"
                    lines.append(line)
                content = ("\n".join(lines) + "\n").encode()
            copy.writestr(item, content)
    return out


def newest_jar():
    jars = [j for j in glob.glob(os.path.join(REPO, "target", "invmgr-*.jar"))]
    return max(jars, key=os.path.getmtime) if jars else None


def app(args):
    jar = args.jar or newest_jar()
    for what, path in (("jar", jar), ("Java", os.path.join(args.java, "bin", "java")),
                       ("recording", args.recording), ("python-xlib", os.path.join(args.pylib, "Xlib"))):
        if not path or not os.path.exists(path):
            sys.exit(f"STOPPED: no {what} at {path}")
    run = new_run(RUNS, "app-" + time.strftime("%Y%m%d-%H%M%S"))
    notes = [f"jar: {jar}"]
    if args.onnxruntime:
        jar = with_onnxruntime(jar, args.onnxruntime, os.path.join(run, "invmgr-other-onnxruntime.jar"))
        notes.append(f"with ONNX Runtime swapped for {args.onnxruntime}")
    reads = {"jdk": args.java, "invmgr.jar": jar, "recording.wav": args.recording,
             "vmtest": os.path.join(REPO, "tools", "vmtest"), "pylib": args.pylib}
    launch = ["/mnt/read/jdk/bin/java", "-jar", "/mnt/read/invmgr.jar"]
    rc = seal(run, reads, ["python3", "/mnt/harness/app_inside.py", "/mnt/run/results",
                           "/mnt/read/recording.wav"] + launch,
              {"PYTHONPATH": "/mnt/read/pylib", "SEALED_VMTEST": "/mnt/read/vmtest"}, linger=10)
    if rc in SETUP:
        print(f"STOPPED: the seal could not set up {SETUP[rc]}; {run}/results/command.log and "
              f"{run}/net/ say more")
        return 2
    findings, information, accounted = judge(run, "app")
    log = open(os.path.join(run, "results", "command.log"), errors="replace").read()
    notes += [line for line in log.splitlines() if line.startswith(("sealed:", "PASS", "FAIL"))]
    print(report(run, "InvMgr, the desktop jar, sealed", rc, findings, information, accounted, notes), end="")
    tidy(run, args.keep, findings)
    return 1 if findings else (3 if rc else 0)


def selftest(args):
    java = os.path.join(args.java, "bin", "java")
    if not os.path.exists(java):
        sys.exit(f"STOPPED: no Java at {java}")
    parent = os.path.join(RUNS, "selftest-" + time.strftime("%Y%m%d-%H%M%S"))
    failed = []
    for canary, expected in CANARIES.items():
        run = new_run(parent, canary)
        rc = seal(run, {"jdk": args.java}, ["/mnt/read/jdk/bin/java", "/mnt/harness/Canary.java", canary],
                  {}, linger=3)
        if rc in SETUP:
            print(f"STOPPED: the seal could not set up {SETUP[rc]}; see {run}")
            return 2
        findings, information, accounted = judge(run, "selftest")
        kinds = {kind for kind, _ in findings}
        ok = kinds == expected and rc == 0
        if canary == "bus":
            ok = ok and bool(information)
        print(("PASS " if ok else "FAIL ") + f"{canary}: expected {sorted(expected) or 'nothing'}, "
              f"found {sorted(kinds) or 'nothing'}" + ("" if rc == 0 else f", exit status {rc}"))
        for kind, text in findings:
            print(f"    {kind}: {text}")
        report(run, f"canary {canary}", rc, findings, information, accounted)
        if not ok:
            failed.append(canary)
        tidy(run, args.keep, failed and failed[-1] == canary)
    print("selftest: " + ("every canary caught as expected" if not failed else "FAILED: " + ", ".join(failed)))
    return 1 if failed else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = parser.add_subparsers(dest="mode", required=True)
    a = sub.add_parser("app")
    a.add_argument("--jar")
    a.add_argument("--recording", default=DEFAULT_RECORDING)
    a.add_argument("--onnxruntime")
    a.add_argument("--pylib", default=os.environ.get("SEALED_PYLIB") or DEFAULT_PYLIB)
    s = sub.add_parser("selftest")
    for p in (a, s):
        p.add_argument("--java", default=DEFAULT_JAVA)
        p.add_argument("--keep", action="store_true")
    args = parser.parse_args()
    problem = unavailable()
    if problem:
        sys.exit(f"STOPPED: {problem}")
    sys.exit(app(args) if args.mode == "app" else selftest(args))


if __name__ == "__main__":
    main()
