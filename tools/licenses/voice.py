"""Proving where every byte of the speech libraries built here came from.

tools/desktop/build-voice.sh builds three libraries for each desktop system (the bridge between
Java and the recognizer, Moonshine, and ONNX Runtime) and tools/android/build-moonshine.sh builds
Moonshine and ONNX Runtime for the phone. With tools/desktop/link-inputs.py each script records,
for each library, its SHA-256 and every file the linker was given to make it:
src/desktop/voice-links for the desktop, src/android/voice-links for the phone. This module takes a speech library found in a jar,
a download or an APK, finds its record, checks that the record is of this very file, and gives
every input to the origin whose native_inputs name it.

Zig's linker writes no map, so a desktop record goes by input file, not by section: an origin can
be credited for an archive the library took nothing from. That can only add a license that does
not apply, never leave one out. The phone's records are made from the NDK linker's maps and name
only files each library took a part of.
"""
from pathlib import Path

import native

PLATFORMS = ("linux-x64", "windows-x64")
# The speech libraries the phone build links itself, by the folder an APK keeps them in.
ANDROID = {"arm64-v8a": ("libmoonshine.so", "libonnxruntime.so")}


def speech_library(path):
    """(platform, file name) when the path is one of the speech libraries built here, else None."""
    parts = path.replace("!", "/").split("/")
    if len(parts) >= 3 and parts[-3] == "voice" and parts[-2] in PLATFORMS and parts[-1] != "files.txt":
        return parts[-2], parts[-1]
    if len(parts) >= 3 and parts[-3] == "lib" and parts[-1] in ANDROID.get(parts[-2], ()):
        return parts[-2], parts[-1]
    return None


def attribute(leaf, ctx, report, company):
    """Claims a speech library by its link record. Returns False when the leaf is not a speech
    library, so it is checked like any other file. company is the maker a Windows library names
    inside itself, or None."""
    found = speech_library(leaf.path)
    if not found:
        return False
    platform, name = found
    default = "src/android/voice-links" if platform in ANDROID else "src/desktop/voice-links"
    folder = ctx.args.voice_links or Path(ctx.places["repo"], default)
    record = Path(folder, platform, name + ".inputs")
    if not record.exists():
        script = "tools/android/build-moonshine.sh" if platform in ANDROID else "tools/desktop/build-voice.sh"
        report.unproven.append((leaf.path, f"a speech library with no link record at {record}; {script} writes them"))
        return True
    lines = [line for line in record.read_text().splitlines() if line.strip()]
    if not lines or lines[0].split() != ["sha256", leaf.sha256]:
        report.unproven.append((leaf.path, f"the link record {record} is of another build of this library"))
        return True
    credited = set()
    for path in lines[1:]:
        hits = native.origin_of(path, ctx.origins, ctx.places)
        if len(hits) == 1:
            report.count(hits[0], "speech library link inputs")
            report.native_inputs.add(path)
            credited.add(hits[0])
        elif hits:
            report.ambiguous.append((f"{leaf.path} input {path}", sorted(hits)))
        else:
            report.unproven.append((f"{leaf.path} input {path}", "no origin's native_inputs name this file"))
    if company and not any(company in ctx.origins[o].get("pe_company", []) for o in credited):
        # ONNX Runtime's DLL names Microsoft as its maker, from ONNX Runtime's own version resource;
        # any other maker would mean a file the record does not account for.
        report.unproven.append((leaf.path, f"made by {company!r}, which none of its inputs' origins records"))
        return True
    report.claim("(native, by link record)", leaf)
    return True
