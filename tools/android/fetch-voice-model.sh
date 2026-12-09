#!/usr/bin/env bash
# Fetches the speech model Voice Command uses into the Android app's assets, where the build
# stores it uncompressed inside the APK and the app reads it in place.
#
# The model is Moonshine v2 Small, streaming, English (MIT): eight files, 142.5 MB, from Moonshine's
# own download server. Each file must match the SHA-256 written below, which is what was tested on
# the phone; a file that differs is refused and the script stops. A file already present with the
# right hash is not fetched again.
#
# usage: tools/android/fetch-voice-model.sh [output folder]
# The output folder defaults to src/android/assets/moonshine-small-streaming-en, which git ignores
# because the files are fetched rather than kept in the repository. Run it once per machine before
# the first Android build, like build-moonshine.sh. Needs curl and network access. The app itself
# never touches the network: the model travels inside the APK.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
OUT="${1:-$HERE/../../src/android/assets/moonshine-small-streaming-en}"
SOURCE="https://download.moonshine.ai/model/small-streaming-en/quantized_26_11_02"

# The files and their SHA-256, read 2026-11-09 from the copies run on the test phone.
FILES=(
    "adapter.ort 100d4806a3ba19b739fa9ae5c952e4d5267983090eea4a085e08d3e0bfd6875b"
    "cross_kv.ort aa0ed033b7065ef744c36dce00228c708b43f2f2410e8ec782a960105c8595f7"
    "decoder_kv.ort e4fae3869851b861177b5e1619c77ec9262365b2747ec322298d11753e88b38d"
    "encoder.ort f61486dc7b017cee99196366dcc977a173f45f2f387b0b7977695d0f0565d234"
    "frontend.model.ort 4a8d5ef7e99a5e3011dbf09ffac4176056587f2aec20f885d606b9f55fbed408"
    "frontend.weights.ort 5379f3dfebe849c6cbacf84f0aa7441956f9572efe1720d44aa267e7dff93056"
    "streaming_config.json 26f02b6afb22d60871a5efd85c3d38e569cc0ddb6c5eb6e93d3260152ae8a47a"
    "tokenizer.bin 6884b35fd6377d4c4d32336a0bc152f36b64d1e45b6503683cdc238250a8472d"
)

mkdir -p "$OUT"
for entry in "${FILES[@]}"; do
    name="${entry%% *}"
    want="${entry##* }"
    target="$OUT/$name"
    if [ -f "$target" ] && [ "$(sha256sum "$target" | cut -d' ' -f1)" = "$want" ]; then
        continue
    fi
    curl -fsSL -o "$target.part" "$SOURCE/$name"
    got="$(sha256sum "$target.part" | cut -d' ' -f1)"
    if [ "$got" != "$want" ]; then
        rm -f "$target.part"
        echo "STOPPED: $name has SHA-256 $got, not the $want that was tested." >&2
        exit 1
    fi
    mv "$target.part" "$target"
done
echo "The voice model is in $OUT, every file checked:"
ls -l "$OUT"
