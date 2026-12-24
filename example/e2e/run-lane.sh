#!/bin/bash
# Lane runner with flake-adjusted retry economics.
#
# Why this exists: media-establishment legs fail stochastically on emulators
# (documented in AGENTS.md — the identical binary flip-flops pass/fail
# back-to-back on one boot, failure upstream of all library code). Per-leg
# faith is meaningless at that base rate, and manual discrimination burns
# operator time on exactly the choreography this script automates.
#
# Semantics:
#   - up to N attempts (default 3), stop at first green
#   - verdict is transparent: "green on attempt K/N" vs "red across N"
#   - pass-if-any-green is correct ONLY because the failure mode is
#     stochastic absence, never wrong behavior — a leg that genuinely
#     misbehaves fails every attempt identically. Do not use this runner
#     to excuse assertion-shape flakiness in non-media lanes.
#   - persistent red across all attempts on media lanes means the boot is
#     decayed, not the product: cold-boot the emulator and run once more
#     before believing anything (the operator does this, deliberately —
#     the script never kills emulators on a shared machine).
#
# Usage: e2e/run-lane.sh <lane-file> [attempts]   — from example/
#    e.g. e2e/run-lane.sh e2e/voice-assistant.test.ts
#         e2e/run-lane.sh e2e/uxr-enforcement.test.ts 5

set -u
LANE="$1"
ATTEMPTS="${2:-3}"
CONFIG="android.att.release"

if [ ! -f "$LANE" ]; then
    echo "lane not found: $LANE" >&2
    exit 2
fi

for attempt in $(seq 1 "$ATTEMPTS"); do
    echo "=== attempt $attempt/$ATTEMPTS: $LANE"
    yarn detox test --configuration "$CONFIG" "$LANE" 2>&1 | tee "/tmp/lane-attempt-$attempt.log" | tail -3
    # Green = a Tests summary line with no "failed" segment: jest prints
    # "Tests: 3 passed, 3 total" when green and inserts "N failed" when not.
    if grep "^Tests:" "/tmp/lane-attempt-$attempt.log" | grep -qv "failed"; then
        echo "VERDICT: green on attempt $attempt/$ATTEMPTS — $LANE"
        exit 0
    fi
    echo "--- attempt $attempt red; $(grep -oE '[0-9]+ failed' "/tmp/lane-attempt-$attempt.log" | head -1) (see /tmp/lane-attempt-$attempt.log)"
done

echo "VERDICT: red across $ATTEMPTS attempts — $LANE"
echo "Doctrine: persistent red on media lanes is boot decay until proven"
echo "otherwise. Cold-boot the emulator and run once more before believing it."
exit 1
