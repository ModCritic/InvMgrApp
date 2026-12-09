# The patched Moonshine

Voice Command recognizes speech with [Moonshine](https://github.com/moonshine-ai/moonshine) and
its v2 Small streaming English model, all on the device. Moonshine's library also does text to
speech, speaker diarization and text embeddings, and its prebuilt Android package carries all of
it: the runtimes for its voices, eight short recordings of real speakers from the VCTK corpus
compiled in as data, and the code diarization brings with it (Eigen, kaldi-native-fbank, kissfft
and a port of pyannote). The app needs none of that.

`0001-build-speech-recognition-alone.patch` adds a build option, `MOONSHINE_ASR_ONLY`, that leaves
all of it out. The patch's own header lists the three changes. Built that way, the Android library
is 3.96 MB instead of 11.27 MB, and on a Galaxy S9 it gave the same transcripts as Moonshine's
prebuilt library, word for word, on six test recordings (checked 2026-11-06).

## License

**This folder is MIT, not 0BSD.** The patch changes Moonshine's files, which are MIT, so the patch
is under Moonshine's terms too, including the one new file it adds. `LICENSE` is Moonshine's own
LICENSE file from the `v0.1.6` release, copied unchanged. It also describes licenses for some of
Moonshine's models; the one the app uses, the English streaming model, is MIT.

## Using it

```bash
tools/android/build-moonshine.sh
```

It clones Moonshine's repository at the `v0.1.6` tag, checks the tag still leads to the commit
written in the script, and applies the patch. It builds ONNX Runtime from its own source with
`tools/onnxruntime` for Android 5.0, in place of the prebuilt copy Moonshine carries, which is
built for Android 8.0 and does not load on Android 5 or 6. Then it builds `libmoonshine.so` for
64-bit Android with the NDK, and writes both to `src/android/jniLibs/arm64-v8a`, or to the folder
given as its argument. It needs git, network access for the clones, the Android NDK the Android
build installs, and `cmake` and `ninja` (`uv tool install cmake ninja`).
