# Gets Moonshine's source for building Voice Command's speech recognizer. Sourced, not run, by
# tools/android/build-moonshine.sh and tools/desktop/build-voice.sh, so the phone and the desktop
# build exactly the same code.
#
# moonshine_source <folder> <path>...  clones Moonshine at the pinned commit into <folder>, with
#                                       only the listed paths checked out, and applies the patch
#                                       beside this file, which leaves out everything but speech
#                                       recognition

MOONSHINE_UPSTREAM="https://github.com/moonshine-ai/moonshine.git"
MOONSHINE_TAG="v0.1.6"
# The commit MOONSHINE_TAG led to on 2026-11-06, read with `git ls-remote`. A tag can be moved to
# other code by anyone who can push to Moonshine's repository; a commit hash is worked out from the
# code.
MOONSHINE_COMMIT="d8d8fa29d05ca67441a7719e70099f9f48917a93"
MOONSHINE_PATCH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/0001-build-speech-recognition-alone.patch"

moonshine_source() {
    local folder="$1"
    shift
    # The rest of the repository is large, so the clone fetches only the files of the paths asked
    # for. The -c turns off git's detached HEAD advice, which would bury the one line that matters
    # if the check below stops.
    git -c advice.detachedHead=false clone --quiet --depth 1 --filter=blob:none --sparse \
        --branch "$MOONSHINE_TAG" "$MOONSHINE_UPSTREAM" "$folder"
    local got
    got="$(git -C "$folder" rev-parse HEAD)"
    if [ "$got" != "$MOONSHINE_COMMIT" ]; then
        echo "STOPPED: Moonshine's $MOONSHINE_TAG tag now leads to commit $got, not $MOONSHINE_COMMIT." >&2
        echo "Nothing was built. Find out why the tag moved before trusting what it leads to." >&2
        return 1
    fi
    git -C "$folder" sparse-checkout set "$@"
    git -C "$folder" apply "$MOONSHINE_PATCH"
}
