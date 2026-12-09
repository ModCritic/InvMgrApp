#!/usr/bin/env bash
#
# Mutation check for the 3D view's skip: break each rule on purpose and confirm the test written
# for it notices.
#
# The rule being checked: any control touched while the camera flies into the room or back out
# of it (a key, a mouse press, a finger) lands the flight at once, wherever it has got to. Bare
# mouse movement does not. A request made before anything has started moving, while the 2D bars
# are still sliding away, is remembered rather than dropped. The code lives in
# ThreeDControls (which input counts) and View3D (skipTransition, prepare, openWithDescent); the
# tests are ThreeDSkipTest.
#
# Why by hand rather than in mutation-sweep.sh: those tests open a window, and the headless sweep
# deliberately runs only tests that do not.
#
# Three guards. The first two were bought the hard way on this project:
#
#   * The md5 check. A pattern that matches nothing leaves the source untouched, the tests pass,
#     and the case reports SURVIVED while having tested nothing at all. Every case here asserts
#     the file actually changed before it runs anything.
#   * Reverting from a copy, never from `git checkout`. An earlier sweep destroyed uncommitted
#     work that way and silently compared the old build against the new tests.
#   * The named test must be the one that fails. Each case says which tests should catch it and
#     reads Surefire's report for exactly those. A red build alone proves nothing: a break that
#     does not compile fails the build too, and so does a -Dtest= pattern that matches no test.
#     Both show up here as DID NOT RUN, never as caught.
#
# Usage:
#   DRY=1 bash tools/golden/byhand-threed-skip.sh
#       Checks every pattern against a COPY of its file and prints the change. No Maven, no
#       window, and the source is never touched, so it is safe while something else is building.
#   bash tools/golden/byhand-threed-skip.sh
#       The real run: a Maven test run per case, 138 s in all on 2026-11-12. Run it under a memory
#       cap (each run starts a Maven build and a JavaFX window), for example
#       systemd-run --user --scope -p MemoryMax=6G -p MemorySwapMax=0 bash <this script>,
#       with DISPLAY pointing at a 2560x1440 screen (Xvfb :99 -screen 0 2560x1440x24 will do),
#       and with nothing else building in this checkout, since both would compile into target/.

set -uo pipefail
cd "$(dirname "$0")/../.."

CONTROLS=src/main/java/com/modcritic/invmgr/ui/ThreeDControls.java
VIEW=src/main/java/com/modcritic/invmgr/ui/View3D.java
CONTROLS_BACKUP=$(mktemp)
VIEW_BACKUP=$(mktemp)
MVN=${MVN:-mvn}
CLASS=ThreeDSkipTest
REPORT=target/surefire-reports/TEST-com.modcritic.invmgr.ui.$CLASS.xml
LOG=${TMPDIR:-/tmp}/threed-skip-mutation.log
DRY=${DRY:-0}

cp "$CONTROLS" "$CONTROLS_BACKUP"
cp "$VIEW" "$VIEW_BACKUP"
restore_all() {
    cp "$CONTROLS_BACKUP" "$CONTROLS"
    cp "$VIEW_BACKUP" "$VIEW"
}
# BOTH files, always, for the reason byhand-b9.sh gives: restoring only the file a case named
# once left a mutation in the other for the rest of the run.
if [ "$DRY" = 1 ]; then
    trap 'rm -f "$CONTROLS_BACKUP" "$VIEW_BACKUP"' EXIT
else
    trap 'restore_all; rm -f "$CONTROLS_BACKUP" "$VIEW_BACKUP"' EXIT
fi

caught=0
survived=0
broken=0

# The names of the test cases in Surefire's report, one per line, each followed by "pass" or
# "fail" (a failure or an error both count as fail).
report_cases() {
    python3 -I - "$REPORT" <<'EOF'
import sys
import xml.etree.ElementTree as ET
for case in ET.parse(sys.argv[1]).getroot().iter("testcase"):
    red = case.find("failure") is not None or case.find("error") is not None
    print(case.get("name"), "fail" if red else "pass")
EOF
}

run_tests() {
    rm -f "$REPORT"
    $MVN -B -q test -Dtest="$1" > "$LOG" 2>&1
    [ -f "$REPORT" ]
}

# run_case <what the break does> <file> <tests that must catch it, space-separated> <perl pattern>
run_case() {
    local name="$1" src="$2" expected="$3" pattern="$4"
    local target before after cases missing="" missed=""

    target=$src
    [ "$DRY" = 1 ] && target=$(mktemp) && cp "$src" "$target"
    before=$(md5sum "$target" | cut -d' ' -f1)
    perl -0pi -e "$pattern" "$target"
    after=$(md5sum "$target" | cut -d' ' -f1)

    if [ "$before" = "$after" ]; then
        echo "  BROKEN PATTERN  $name  (matched nothing, so nothing was tested)"
        broken=$((broken + 1))
        if [ "$DRY" = 1 ]; then
            rm -f "$target"
        else
            restore_all
        fi
        return
    fi

    if [ "$DRY" = 1 ]; then
        echo "  applies         $name"
        diff "$src" "$target" | grep '^[<>]' | sed 's/^/                    /'
        rm -f "$target"
        return
    fi

    if ! run_tests "$CLASS#${expected// /+}"; then
        echo "  DID NOT RUN     $name  (no test report: most likely the break does not compile;"
        echo "                  see $LOG)"
        broken=$((broken + 1))
        restore_all
        return
    fi

    cases=$(report_cases)
    for test in $expected; do
        if ! grep -q "^$test " <<< "$cases"; then
            missing="$missing $test"
        elif ! grep -qx "$test fail" <<< "$cases"; then
            missed="$missed $test"
        fi
    done

    if [ -n "$missing" ]; then
        echo "  DID NOT RUN     $name  (not in the report:$missing)"
        broken=$((broken + 1))
    elif [ -n "$missed" ]; then
        echo "  SURVIVED        $name  (still green:$missed)"
        survived=$((survived + 1))
    else
        echo "  caught          $name"
        caught=$((caught + 1))
    fi

    restore_all
}

if [ "$DRY" = 1 ]; then
    echo "Dry run: each pattern is applied to a copy of its file; nothing is built or run."
else
    if [ -z "${DISPLAY:-}" ]; then
        echo "DISPLAY is not set. These tests open a window; point DISPLAY at a 2560x1440 screen."
        exit 1
    fi
    echo "Baseline first: an unbroken run must PASS, or every case below is meaningless."
    if run_tests "$CLASS" && ! report_cases | grep -q ' fail$'; then
        echo "  baseline green"
    else
        echo "  BASELINE IS RED. Fix that before reading anything below."
        tail -25 "$LOG"
        exit 1
    fi
fi

echo
echo "Mutations:"

# --- which input counts (ThreeDControls) -----------------------------------------------------
run_case "bare mouse movement asks to land" "$CONTROLS" \
    "theMouseSkipsOnlyWhenItMeansIt" \
    's/(        if \(isFinger\(event\)\) \{\n            return;\n        \}\n)(        if \(!capturing\) \{\n            \/\/ Pointing rather than looking\.)/$1        onAnyInput.run();\n$2/'

run_case "a mouse press does not ask to land" "$CONTROLS" \
    "theMouseSkipsOnlyWhenItMeansIt" \
    's/(        lastPointerY = event\.getSceneY\(\);\n)        onAnyInput\.run\(\);\n(        \/\/ Once you start dragging)/$1$2/'

run_case "a fresh key press does not ask to land" "$CONTROLS" \
    "skippingDuringTheDescent aRealKeyPressSkips skippingTheAscentRestoresEverything" \
    's/        if \(changed && pressed\) \{\n            onAnyInput\.run\(\);/        if (false && changed && pressed) {\n            onAnyInput.run();/'

# --- a request made before anything moves (View3D) ------------------------------------------
run_case "openWithDescent ignores a request made before it ran" "$VIEW" \
    "skippingBeforeTheFlightExists" \
    's/        if \(skipping\) \{\n            collapseEntry\(\);\n            return;/        if (false && skipping) {\n            collapseEntry();\n            return;/'

run_case "prepare does not mark the way in as started" "$VIEW" \
    "skippingBeforeTheFlightExists" \
    's/        entering = true;\n(        skipping = false;\n        buildRoom\(state, scene\);)/$1/'

# --- the skip itself (View3D) ---------------------------------------------------------------
# The fade is still cut short, but the fall then runs its full 2230 ms. aRealKeyPressSkips is in
# the list for a reason: its key arrives during the fade, so it can only see this through the
# fall's own clock.
run_case "skipTransition never sets its flag" "$VIEW" \
    "aRealKeyPressSkips skippingDuringTheDescent skippingTheAscentRestoresEverything" \
    's/        skipping = true;\n(        if \(flight == null && \(entryFade)/$1/'

echo
if [ "$DRY" = 1 ]; then
    echo "broken $broken"
    [ "$broken" -eq 0 ]
else
    echo "caught $caught, survived $survived, broken $broken"
    [ "$survived" -eq 0 ] && [ "$broken" -eq 0 ]
fi
