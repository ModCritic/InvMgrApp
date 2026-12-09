# ONNX Runtime, built here

Voice Command's speech recognizer, Moonshine, runs its model on
[ONNX Runtime](https://github.com/microsoft/onnxruntime). On the desktop the app builds ONNX Runtime
itself, for 64-bit Linux and 64-bit Windows, with [Zig](https://ziglang.org) (clang, LLVM's C++
library and MinGW-w64), instead of taking Microsoft's prebuilt libraries. Two reasons, both about
Windows:

- **Microsoft's Windows DLL needs Microsoft's Visual C++ runtime** (`MSVCP140`, `MSVCP140_1`,
  `VCRUNTIME140`, `VCRUNTIME140_1`), which a clean Windows does not have, and whose license does
  not let an app hand those files on. This build links LLVM's C++ library in and imports only
  Windows' own DLLs and its Universal C Runtime.
- **Microsoft's Windows DLL is its telemetry build.** It registers an event provider in Microsoft's
  telemetry group and writes events with model names, hashes, error text and graphics driver
  versions, which Windows' diagnostic data service can collect. This build registers no event
  provider at all, and does not look at graphics hardware.

Both builds are ONNX Runtime's "minimal" build, which runs only models in its own `.ort` format,
cut down to the operators Moonshine's models use; Moonshine builds its Android library the same way.
They are about a third of the size of Microsoft's: 6.3 MB against 14.2 MB on Windows, 6.7 MB against
22.3 MB on Linux. Two builds made from scratch come out byte for byte the same.

## On the phone

The phone's library is built here too, since 2026-11-21, with the Android NDK's own compiler
instead of Zig: the same source, patch and operators, for 64-bit Android phones from Android 5.0
on, with Arm's KleidiAI kernels as in Moonshine's own build. Moonshine carries a prebuilt copy,
but it is built for Android 8.0, and Android 5 and 6 refuse to load it: it calls C library
functions they lack (`__write_chk` and others), and Android 5 cannot read its symbol lookup table
at all. Built for Android 5.0, the library loads and transcribes on Android 5.0 and 6.0, and two
builds made from scratch come out byte for byte the same. The patch
changes one line an Android build compiles, a model file opened through `std::filesystem::path`,
which opens the same file; the rest of it is for Windows and x86 only.

## The patch

`0001-build-with-zig-for-linux-and-windows.patch` is what lets Zig build it; its own description
lists every change. The largest part is the math library's assembly kernels on Windows: ONNX
Runtime assembles those with Microsoft's assembler, which only runs on Windows, so this build uses
the kernels written for Linux instead and tells the compiler to call them the way Linux code
expects (`__attribute__((sysv_abi))`). A call made the wrong way is a compile error, not a wrong
answer. With that, the math library's own test suite passes all 27,931 of its tests for Windows,
run under Wine, the same count as on Linux. On Windows 10, with processors offering SSE only, AVX
and AVX2, this build and Microsoft's gave the same transcripts, word for word, at the same speed.
On a processor with AVX-512 they can differ by a word: Microsoft's build uses AVX-512 kernels that
the minimal build leaves out.

## License

**This folder is MIT and Apache-2.0, not 0BSD.** The patch changes ONNX Runtime's files, so it is
under their terms: MIT for ONNX Runtime's own files, and the Apache License 2.0 for four that
came from TensorFlow, which the patch's description names as changed. `LICENSE` is ONNX Runtime's
own LICENSE file from the `v1.23.2` release, copied unchanged, and `LICENSE-APACHE-2.0` is the
Apache License 2.0.

## Using it

`source.sh` is loaded by `tools/desktop/build-voice.sh`, which builds everything Voice Command needs
on the desktop, and by `tools/android/build-moonshine.sh`, which does the same for the phone.
`ORT_UPSTREAM` names another copy of ONNX Runtime's repository to clone from, such as one on this
machine; the commit check still applies. GitHub answered 404 for the repository on 2026-11-21. `onnxruntime_source` clones ONNX Runtime at the `v1.23.2` tag, checks the tag still
leads to the commit written in the script, checks out only the folders the build reads, downloads
the dependency archives the build uses and checks each against the SHA-256 in the script, and
applies the patch. `onnxruntime_build` builds one system's library with Zig. With the two builds,
`build-voice.sh` took 12 minutes on a 12-thread machine with 8 compiles at a time, and about 5 GB
of disk while it ran.
