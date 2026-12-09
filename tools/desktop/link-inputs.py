#!/usr/bin/env python3
"""Records what went into each speech library the build scripts link, for the license check.

usage: link-inputs.py <build log or linker map> <work folder> <records folder> <shipped file>...
Each shipped file is given as <platform>:<path to the shipped file>=<the name the linker wrote>@<the
folder the link ran in>, for example
linux-x64:/x/out/libonnxruntime.so.1=libonnxruntime.so.1.23.2@/x/ort-linux/cmake.

tools/desktop/build-voice.sh runs Zig with ZIG_VERBOSE_LINK=1, which makes Zig print every linker
command it runs: the objects and archives a library is made from, including the ones Zig adds on its
own (its C++ library, its runtime support code, the MinGW start-up files). Zig prints the link of
each library exactly as it runs it, and a library that names a file on its link line may take
nothing from it, so such a record can name more than the library holds. For a license record that
errs on the safe side: it can only ever list a license that does not apply.

tools/android/build-moonshine.sh gives the Android NDK's linker -Map instead, and passes the map,
named after the library it describes (libmoonshine.so.map). A map names the file, and the member of
an archive, that each part of the library came from, so the record names only files the library
took something from. The compiler driver hands the linker its C++ library by name rather than by
path, which is why a log of the command would not do there.

For each shipped file this finds the last link that wrote it and writes
<records folder>/<platform>/<file name>.inputs: a first line "sha256 <hash of the shipped file>",
then one linker input per line. Paths inside the build's temporary folder start with {work} and
files in Zig's cache with {zig-cache} (the cache's own hash folder dropped), so two builds write
the same records.
"""
import hashlib
import os
import re
import sys
from pathlib import Path

INPUT = re.compile(r"\.(o|obj|a|lib|res|so(\.\d+)*)$")
# Options whose next word is a name or a setting, never an input.
TAKES_VALUE = {"-o", "--soname", "-soname", "-h", "-m", "-z", "-mllvm", "--dynamic-linker", "-T",
               "--version-script", "-L", "-rpath", "--rpath"}


# A line of an lld map: address, load address, size, alignment, then the text, indented by 8 for
# a part taken from an input file ("CMakeFiles/x.dir/a.cpp.o:(.text)", "libc++_static.a(new.o):(.text)").
MAP_LINE = re.compile(r"^\s*[0-9a-f]+\s+[0-9a-f]+\s+([0-9a-f]+)\s+\d+ {9}(\S.*)$")


def map_inputs(path):
    """Every file an lld map says the library took a part of, archives by their own path, in order."""
    seen = []
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        m = MAP_LINE.match(line)
        if not m or int(m.group(1), 16) == 0:
            continue
        source = m.group(2).rsplit(":(", 1)[0]
        source = re.sub(r"\([^()]*\)$", "", source)
        if source not in seen:
            seen.append(source)
    return seen


def links(log):
    """(output name, [inputs]) for every link Zig printed, in order, or the one link a map describes."""
    if log.name.endswith(".map"):
        yield log.name[:-len(".map")], map_inputs(log)
        return
    for line in log.read_text(encoding="utf-8", errors="replace").splitlines():
        words = line.split()
        if not words or words[0] not in ("ld.lld", "lld-link"):
            continue
        output, inputs = None, []
        for i, word in enumerate(words):
            if word == "-o" and i + 1 < len(words):
                output = words[i + 1]
            elif word.upper().startswith("-OUT:"):
                output = word[5:]
            elif not word.startswith("-") and INPUT.search(word) and words[i - 1] not in TAKES_VALUE:
                inputs.append(word)
        if output:
            yield os.path.basename(output), inputs


def normalized(path, where, work):
    if path == "<internal>":
        # What the linker writes itself from its inputs: symbol tables, relocations.
        return path
    path = os.path.normpath(os.path.join(where, path))
    cache = os.path.join(os.path.expanduser("~"), ".cache", "zig", "o") + os.sep
    if path.startswith(cache):
        return "{zig-cache}/" + path[len(cache):].split(os.sep, 1)[1]
    if path == work or path.startswith(work + os.sep):
        path = "{work}" + path[len(work):]
    # CMake names the folder for an object built from a source outside its tree after that source's
    # absolute path, with the leading slash dropped, so the temporary folder can also sit mid-path.
    return path.replace(work.lstrip(os.sep), "{work}")


def main():
    if len(sys.argv) < 5:
        sys.exit(__doc__)
    log, work, records = (Path(a) for a in sys.argv[1:4])
    work = os.path.normpath(work)
    found = {}
    for output, inputs in links(log):
        found[output] = inputs
    for spec in sys.argv[4:]:
        shipped, linked = spec.split("=", 1)
        linked_name, where = linked.split("@", 1)
        platform, shipped_path = shipped.split(":", 1)
        if linked_name not in found:
            sys.exit(f"link-inputs.py: the log shows no link that wrote {linked_name}")
        digest = hashlib.sha256(Path(shipped_path).read_bytes()).hexdigest()
        lines = [f"sha256 {digest}"] + [normalized(p, where, work) for p in found[linked_name]]
        out = records / platform / (os.path.basename(shipped_path) + ".inputs")
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
