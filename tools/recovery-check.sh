#!/bin/bash
# Run on a disposable emulator after selecting M4SaveTest in the debug app.
set -euo pipefail
: "${ANDROID_SERIAL:?Set ANDROID_SERIAL to a disposable emulator serial}"
[[ "$ANDROID_SERIAL" == emulator-* ]] || { echo "Use a disposable emulator." >&2; exit 1; }
runner=dev.localreels.app.test/androidx.test.runner.AndroidJUnitRunner
run_instrumentation() {
    local result
    result=$(adb shell am instrument -w "$@" "$runner")
    printf '%s\n' "$result"
    grep -Eq '^OK \([1-9][0-9]* tests?\)' <<<"$result"
}
for phase in write read; do
    adb shell am force-stop dev.localreels.app
    run_instrumentation -e recoveryProcess "$phase" -e class dev.localreels.app.RecoveryTest#resumeAcrossProcesses
done
run_instrumentation -e saveFixtures true -e disposableSessionTest write
run_instrumentation -e disposableSessionTest read -e class dev.localreels.app.VerificationTest#persistAcrossLaunches
