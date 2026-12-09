#!/usr/bin/env python3
"""Breaks the license check on purpose, once for every kind of failure, and confirms it fails.

    python3 tools/licenses/selftest.py

A check that has only ever been seen passing has not been tested. Each case below makes one
thing wrong (a file nobody recorded, a library missing from the registry, a Windows DLL whose
maker its origin does not list, an obligation nobody meets) in a copy, never in the real files,
and requires check.py to exit 1 with the message that names that fault. It also requires the
real registry to pass where it should, so a case cannot succeed by the check failing for some
unrelated reason.

It needs a release's files on this machine; the paths below are 1.0.1's, and can be changed
with the environment variables named beside them. The Linux cases use the downloads in
target/installers and the classes in target/classes, from the last build.
"""
import io
import os
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
HOME = Path.home()
RELEASE = Path(os.environ.get("INVMGR_RELEASE", HOME / "ClaudeWorkspace/InvMgr-release-1.0.1"))
CLONE = Path(os.environ.get("INVMGR_CLONE", HOME / "ClaudeWorkspace/InvMgr-public-clone-1.0.1"))
JAR = RELEASE / "invmgr-1.0.1.jar"
APK = REPO / "target/release/InvMgr-1.0.1-2.apk"
AAB = REPO / "target/release/InvMgr-1.0.1-2.aab"
# 1.0.1 was built before maps were kept; these copies sit beside its release (see their README.txt).
BOM = RELEASE / "InvMgr-1.0.1-2-bom-approximate"
MAP = Path(os.environ.get("INVMGR_LINK_MAP", BOM / "libsubstrate.map"))
LINKED = Path(os.environ.get("INVMGR_LINKED", BOM / "libInvMgr.so"))
COMPILE_LOG = Path(os.environ.get("INVMGR_COMPILE_LOG", BOM / "compile.log"))
# A jar carrying the desktop speech libraries, with the link records tools/desktop/build-voice.sh
# wrote beside them; the newest local build's, since 1.0.1 has none.
VOICE_JAR = Path(os.environ.get("INVMGR_VOICE_JAR") or max(
    (j for j in (REPO / "target").glob("invmgr-*.jar")), key=lambda j: j.stat().st_mtime,
    default=REPO / "target/invmgr.jar"))
VOICE_LINKS = Path(os.environ.get("INVMGR_VOICE_LINKS", REPO / "src/desktop/voice-links"))
# An APK carrying the phone's speech libraries, with the record tools/android/build-moonshine.sh
# wrote; the last local Android build's, since no release has them yet.
PHONE_APK = Path(os.environ.get("INVMGR_PHONE_APK", REPO / "target/gluonfx/aarch64-android/gvm/InvMgr.apk"))
PHONE_LINKS = Path(os.environ.get("INVMGR_PHONE_LINKS", REPO / "src/android/voice-links"))
REGISTRY = (HERE / "registry.toml").read_text()
INSTALLERS = Path(os.environ.get("INVMGR_INSTALLERS", REPO / "target/installers"))
WINDOWS = Path(os.environ.get("INVMGR_WINDOWS", REPO / "target/installers-windows"))
LINUX_CLASSES = Path(os.environ.get("INVMGR_LINUX_CLASSES", REPO / "target/classes"))


def run(*args):
    result = subprocess.run([sys.executable, str(HERE / "check.py"), *map(str, args)],
                            capture_output=True, text=True)
    return result.returncode, result.stdout + result.stderr


def without_origin(text, origin_id):
    start = text.index(f'[[origin]]\nid = "{origin_id}"')
    end = text.find("\n[[origin]]", start + 10)
    return text[:start] + (text[end + 1:] if end >= 0 else "")


def without_component(text, legal_file):
    i = text.index(f'legal_file = "{legal_file}"')
    start = text.rindex("  [[origin.component]]", 0, i)
    end = text.index("  [[origin.component]]", i)
    return text[:start] + text[end:]


def retar(source, dest, change=None, extra=(), mode="w:gz"):
    """A copy of a .tar.gz, or with mode "w:zst" a pacman package, with `change(name, bytes)`
    applied to each file and `extra` (TarInfo, bytes or None) members added."""
    with tarfile.open(source) as src, tarfile.open(dest, mode) as out:
        for member in src:
            data = src.extractfile(member).read() if member.isfile() else None
            if data is not None and change:
                data = change(member.name, data)
                member.size = len(data)
            out.addfile(member, io.BytesIO(data) if data is not None else None)
        for member, data in extra:
            out.addfile(member, io.BytesIO(data) if data is not None else None)


def deb_with_script(source, dest, name, script):
    """A copy of a .deb whose control archive has `script` in place of the file `name`."""
    import linux
    data = source.read_bytes()
    out = bytearray(b"!<arch>\n")
    for member, body in linux.ar_members(data):
        if member.startswith("control.tar"):
            buffer = io.BytesIO()
            with tarfile.open(fileobj=io.BytesIO(body)) as src, tarfile.open(fileobj=buffer, mode="w:xz") as new:
                for info in src:
                    payload = src.extractfile(info).read() if info.isfile() else None
                    if info.name.lstrip("./") == name:
                        payload = script
                        info.size = len(payload)
                    new.addfile(info, io.BytesIO(payload) if payload is not None else None)
            body = buffer.getvalue()
        out += f"{member:<16}{0:<12}{0:<6}{0:<6}{'100644':<8}{len(body):<10}`\n".encode() + body
        if len(body) & 1:
            out += b"\n"
    dest.write_bytes(bytes(out))


def main():
    work = Path(tempfile.mkdtemp(prefix="license-selftest-"))
    results = []

    def case(name, expect, args, registry=None):
        if registry is not None:
            path = work / f"{name}.toml"
            path.write_text(registry)
            args = [*args, "--registry", path]
        code, out = run(*args)
        ok = code == 1 and re.search(expect, out) is not None
        results.append((ok, name, expect if ok else f"expected /{expect}/, exit {code}"))

    def case_without(name, expect, unwanted, args, registry):
        """As case, and the output must also not match `unwanted`."""
        path = work / f"{name}.toml"
        path.write_text(registry)
        code, out = run(*args, "--registry", path)
        ok = code == 1 and re.search(expect, out) is not None and re.search(unwanted, out) is None
        results.append((ok, name, expect if ok else f"expected /{expect}/ and no /{unwanted}/, exit {code}"))

    def passes(name, unwanted, args):
        code, out = run(*args)
        bad = [u for u in unwanted if re.search(u, out)]
        results.append((not bad, name, "clean" if not bad else f"found {bad}"))

    jar_args = ["jar", JAR, "--classes", CLONE / "target/classes", "--repo", CLONE]

    # The real registry proves every leaf; only obligations may fail it.
    passes("jar: every file has one origin", [r"NO PROVEN ORIGIN", r"CLAIMED BY MORE"], jar_args)

    # A file nobody recorded.
    evil = work / "evil.jar"
    shutil.copy(JAR, evil)
    with zipfile.ZipFile(evil, "a") as z:
        z.writestr("com/evil/Payload.class", b"\xca\xfe\xba\xbe" + os.urandom(64))
    case("jar: unknown file", r"com/evil/Payload\.class.*match no input", ["jar", evil, *jar_args[2:]])

    # A Windows DLL by another maker, once its own origin is gone.
    case("jar: DLL maker not recorded", r"made by 'Microsoft Corporation'", jar_args,
         without_origin(REGISTRY, "microsoft-vc-runtime"))

    # An obligation nothing meets.
    case("jar: unmet obligation", r"license-text obligation not met", jar_args,
         REGISTRY.replace('met_by = ["artifact:com/modcritic/invmgr/ui/fonts/OFL.txt", "repo:',
                          'met_by = ["artifact:com/modcritic/invmgr/ui/fonts/NOT-THERE.txt", "repo:', 1))

    # A legal file in an origin's source with no component.
    case("jar: legal file not recorded", r"jpeg_fx\.md, and no component records it",
         [*jar_args, "--release", RELEASE, "--version", "1.0.1"],
         REGISTRY.replace('id = "openjfx-desktop"', 'id = "openjfx-desktop"\nlegal_files = "{release}/openjfx-21-b31-source.tar.gz!jfx-21-31/modules/javafx.graphics/src/main/legal/*.md"', 1)
         .replace('  legal_file = "jpeg_fx.md"\n  in = ["*javafx_iio.dll"', '  in = ["*javafx_iio.dll"', 1))

    if VOICE_JAR.exists() and VOICE_LINKS.is_dir():
        voice_args = ["jar", VOICE_JAR, "--classes", REPO / "target/classes", "--repo", REPO]
        passes("jar: every speech library proven by its link record",
               [r"NO PROVEN ORIGIN", r"CLAIMED BY MORE", r"no link record", r"link record .* another build",
                r"native_inputs name this file"],
               [*voice_args, "--voice-links", VOICE_LINKS])

        def broken_links(name, change):
            folder = work / name
            shutil.copytree(VOICE_LINKS, folder)
            record = folder / "linux-x64" / "libonnxruntime.so.1.inputs"
            record.write_text(change(record.read_text()))
            return folder
        case("jar: a speech library's record from another build", r"libonnxruntime\.so\.1: the link record .* another build",
             [*voice_args, "--voice-links", broken_links("other-build", lambda t: "sha256 " + "0" * 64 + t[t.index("\n"):])])
        case("jar: a speech library input nobody recorded", r"libsurprise\.a.*native_inputs name this file",
             [*voice_args, "--voice-links", broken_links("surprise", lambda t: t + "{work}/elsewhere/libsurprise.a\n")])
        empty = work / "no-records"
        empty.mkdir()
        case("jar: a speech library with no record", r"libmoonshine\.so: a speech library with no link record",
             [*voice_args, "--voice-links", empty])

    if PHONE_APK.exists() and PHONE_LINKS.is_dir():
        # A local build's libsubstrate.so has no link map, so only the speech libraries' lines count.
        phone_args = ["apk", PHONE_APK, "--build", REPO / "target", "--repo", REPO]
        passes("apk: the phone's speech libraries proven, both by their records",
               [r"(?m)^  lib/arm64-v8a/lib(moonshine|onnxruntime)\.so"], [*phone_args, "--voice-links", PHONE_LINKS])
        for library in ("libmoonshine.so", "libonnxruntime.so"):
            stale = work / f"phone-other-build-{library}"
            shutil.copytree(PHONE_LINKS, stale)
            record = stale / "arm64-v8a" / f"{library}.inputs"
            text = record.read_text()
            record.write_text("sha256 " + "0" * 64 + text[text.index("\n"):])
            case(f"apk: the phone's {library} record from another build",
                 rf"lib/arm64-v8a/{re.escape(library)}: the link record .* another build",
                 [*phone_args, "--voice-links", stale])

    if APK.exists() and MAP and MAP.exists():
        apk_args = ["apk", APK, "--repo", CLONE, "--build", REPO / "target", "--native-map", MAP,
                    "--linked", LINKED, "--compile-log", COMPILE_LOG, "--approximate"]
        # Every file has one origin, apart from the one finding the 1.0.1 build really has:
        # Gluon Substrate's own icons and config files, which native-image embedded because
        # Substrate's jar is on its classpath. The next case requires the check to report them.
        passes("apk: every file has one origin, apart from the known Substrate resources",
               [r"(?m)^  (?!native-image resource ).*: (its bytes match|no input|no origin)", r"CLAIMED BY MORE"], apk_args)
        case("apk: Substrate's resources embedded in the library", r"must put nothing in the app", apk_args)
        case("apk: library missing from the registry", r"class androidx/\S+: no input defines this class", apk_args,
             without_origin(REGISTRY, "androidx"))
        case("apk: origin that must never ship", r"must never ship", apk_args,
             REGISTRY.replace('id = "kotlin"\n', 'id = "kotlin"\nallowed = false\n', 1))
        case("apk: license never read", r"has not been read from a file", apk_args,
             REGISTRY.replace('id = "invmgr-icon"\n', 'id = "invmgr-icon"\nlicense_status = "unverified"\n', 1))
        bad_map = work / "extra-input.map"
        lines = MAP.read_text().splitlines()
        at = next(i for i, line in enumerate(lines) if re.search(r"^\s+[0-9a-f]+\s+[0-9a-f]+\s+[0-9a-f]+\s+\d+ \.text$", line))
        lines.insert(at + 1, "             1000             1000      100     4         /somewhere/libsurprise.a(hidden.o):(.text)")
        bad_map.write_text("\n".join(lines) + "\n")
        case("apk: linker input nobody recorded", r"libsurprise\.a\(hidden\.o\).*native_inputs",
             [a if a != MAP else bad_map for a in apk_args])
        case("apk: map from another build, not accepted", r"is not this library", apk_args[:-1])
        case("aab: library in the bundle's own list, not in the registry",
             r"lists com\.google\.guava:listenablefuture:1\.0.*no origin",
             ["aab", AAB, *apk_args[2:]], without_origin(REGISTRY, "guava-listenablefuture"))
    else:
        results.append((False, "apk and aab cases", f"skipped: no link map at {MAP}"))

    downloads = sorted(INSTALLERS.glob("*.tar.gz")) + sorted(INSTALLERS.glob("*.AppImage")) \
        + sorted(INSTALLERS.glob("*.deb")) + sorted(INSTALLERS.glob("*.rpm")) \
        + sorted(INSTALLERS.glob("*.pkg.tar.zst"))
    if len(downloads) == 5 and LINUX_CLASSES.exists():
        sys.path.insert(0, str(HERE))
        tar, appimage, deb, _, pkg = downloads
        linux_args = ["--classes", LINUX_CLASSES]
        for download in downloads:
            passes(f"linux {download.name}: every file has one origin",
                   [r"NO PROVEN ORIGIN", r"CLAIMED BY MORE", r"Traceback"], ["linux", download, *linux_args])

        stray = work / "stray.tar.gz"
        info = tarfile.TarInfo("InvMgr/lib/libstray.so")
        body = b"\x7fELF" + os.urandom(64)
        info.size = len(body)
        retar(tar, stray, extra=[(info, body)])
        case("linux: unknown file", r"InvMgr/lib/libstray\.so.*match no input", ["linux", stray, *linux_args])

        changed = work / "changed.tar.gz"
        retar(tar, changed, change=lambda name, data: data + b"# added\n" if name.endswith("conf/net.properties") else data)
        case("linux: a runtime file jlink did not write", r"conf/net\.properties.*match no input", ["linux", changed, *linux_args])

        escaping = work / "escaping.tar.gz"
        link = tarfile.TarInfo("InvMgr/lib/escape")
        link.type, link.linkname = tarfile.SYMTYPE, "../../../../etc/hostname"
        retar(tar, escaping, extra=[(link, None)])
        case("linux: link out of the download", r"InvMgr/lib/escape: a link to something outside", ["linux", escaping, *linux_args])

        script = work / "script.deb"
        deb_with_script(deb, script, "postinst", b"#!/bin/sh\nset -e\nrm -rf /var/tmp/x\n")
        case("linux: package script that is not ours", r"postinst: written by jpackage.*not postinst with its blanks",
             ["linux", script, *linux_args])

        # pacman runs a package's .INSTALL script as root when it installs it; ours has none.
        hooked = work / "hooked.pkg.tar.zst"
        hook = tarfile.TarInfo(".INSTALL")
        hook_body = b"post_install() {\n    rm -rf /var/tmp/x\n}\n"
        hook.size = len(hook_body)
        retar(pkg, hooked, extra=[(hook, hook_body)], mode="w:zst")
        case("linux: pacman install script that is not ours", r"\.INSTALL.*match no input", ["linux", hooked, *linux_args])

        widened = work / "widened.pkg.tar.zst"
        retar(pkg, widened, mode="w:zst",
              change=lambda name, data: data + b"backup = etc/invmgr.conf\n" if name == ".PKGINFO" else data)
        case("linux: a .PKGINFO line build-linux.sh never writes", r"\.PKGINFO.*not a \.PKGINFO line: 'backup",
             ["linux", widened, *linux_args])

        case("linux: legal file not recorded", r"notices in gcc\.md, and no component records it",
             ["linux", tar, *linux_args], without_component(REGISTRY, "gcc.md"))

        case("linux: a notice that is not the start of its source file",
             r"runtime\.c-notice\.txt: written by .*not the start of",
             ["linux", appimage, *linux_args],
             REGISTRY.replace("dd6cebedcbddde9c82f89b011e8e1d40b6e43868/src/runtime/runtime.c\"",
                              "dd6cebedcbddde9c82f89b011e8e1d40b6e43868/LICENSE\"", 1))

        # A tie that no inner origin explains still fails, and a notice inside the tied file is
        # still found. Here the app's copy of musl's license (its Licenses page text) is no longer
        # recorded as an origin inside the app's own, so the AppImage's copy of the same file has
        # two claimants again.
        recorded = 'inside = "invmgr"\ninputs = ["dir:{classes}"]\nfiles = ["*/ui/licenses/texts/*"]'
        name = "linux: a file two origins claim still carries its notice"
        if recorded in REGISTRY:
            case_without(name, r"CLAIMED BY MORE[\s\S]*squashfs/licenses/musl/COPYRIGHT",
                         r"musl libc 1\.2\.5, Alpine 3\.21's \(inside appimage-runtime\): notice obligation not met",
                         ["linux", appimage, *linux_args], REGISTRY.replace(recorded, recorded.split("\n", 1)[1], 1))
        else:
            results.append((False, name, "the license texts' registry entry no longer reads as this case expects"))

        runtime = work / "runtime.AppImage"
        data = bytearray(appimage.read_bytes())
        data[0x1000] ^= 0xFF
        runtime.write_bytes(bytes(data))
        case("linux: AppImage runtime that is not the pinned one", r"(?m)^  runtime \[elf.*match no input",
             ["linux", runtime, *linux_args])
    else:
        results.append((False, "linux cases", f"skipped: needs the five downloads in {INSTALLERS} and {LINUX_CLASSES}"))

    setups = sorted(WINDOWS.glob("*-windows-x64-setup.exe"))
    if setups and LINUX_CLASSES.exists():
        setup = setups[0]
        passes("windows: every file has one origin", [r"NO PROVEN ORIGIN", r"CLAIMED BY MORE", r"Traceback"],
               ["windows", setup, "--classes", LINUX_CLASSES])

        def broken_copy(name, change):
            folder = work / name
            shutil.copytree(WINDOWS, folder)
            change(folder)
            return ["windows", folder / setup.name, "--classes", LINUX_CLASSES]

        def other_hash(folder):
            log = folder / "build.log"
            log.write_text(re.sub(r"both builds: [0-9a-fA-F]{64}", "both builds: " + "0" * 64, log.read_text()))
        case("windows: a setup that is not the one both builds made", r"setup\.exe: written by .*not the one both builds made",
             broken_copy("other-setup", other_hash))

        def add_to_runtime(folder):
            conf = folder / "app/InvMgr/runtime/conf/net.properties"
            conf.chmod(0o644)
            conf.write_bytes(conf.read_bytes() + b"# added\n")
        case("windows: a runtime file Temurin does not have", r"runtime/conf/net\.properties.*match no input",
             broken_copy("changed-runtime", add_to_runtime))

        def patch_launcher(folder):
            exe = folder / "app/InvMgr/InvMgr.exe"
            exe.chmod(0o644)
            sys.path.insert(0, str(HERE))
            import windows
            data = bytearray(exe.read_bytes())
            text = windows.pe_sections(bytes(data))[".text"]
            at = bytes(data).index(text[:64]) + 200
            data[at] ^= 0xFF
            exe.write_bytes(bytes(data))
        case("windows: a launcher that is not jpackage's", r"InvMgr\.exe: written by .*section \.text differs",
             broken_copy("changed-launcher", patch_launcher))
    else:
        results.append((False, "windows cases", f"skipped: needs a setup in {WINDOWS}"))

    # The published repository, through a throwaway clone so the real one is never touched.
    clone = work / "repo"
    subprocess.run(["git", "clone", "-q", "--shared", "--branch", "public", str(REPO), str(clone)], check=True)
    foreign = clone / "src/main/java/com/modcritic/invmgr/Pasted.java"
    foreign.write_text("/* Copyright (c) 2019 Someone Else. Licensed under the MIT License. */\nclass Pasted {}\n")
    (clone / "vendor").mkdir()
    (clone / "vendor/thing.js").write_text("var x = 1;\n")
    subprocess.run(["git", "-C", str(clone), "add", "-A"], check=True)
    subprocess.run(["git", "-C", str(clone), "-c", "user.name=selftest", "-c", "user.email=selftest@invalid",
                    "commit", "-q", "-m", "selftest"], check=True)
    case("repo: someone else's copyright line in our file", r"Pasted\.java:1.*license or copyright line",
         ["repo", "HEAD", "--repo", clone])
    case("repo: file no origin claims", r"vendor/thing\.js: no origin's repo_paths", ["repo", "HEAD", "--repo", clone])

    shutil.rmtree(work)
    for ok, name, detail in results:
        print(f"{'pass' if ok else 'FAIL'}  {name}: {detail}")
    failed = [r for r in results if not r[0]]
    print(f"\n{len(results) - len(failed)} of {len(results)} cases behaved as they must.")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
