#!/bin/sh
# Runs only on an explicitly selected disposable emulator. No production package or Yuque calls.
set -eu
cd "$(dirname "$0")/.."
. ./scripts/android-env.sh
case "${ANDROID_SERIAL:-}" in
    emulator-*) ;;
    *) echo "Set ANDROID_SERIAL to a disposable emulator (e.g. emulator-5554)." >&2; exit 2 ;;
esac
device_adb() { adb -s "$ANDROID_SERIAL" "$@"; }
[ "$(device_adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ] || {
    echo "Refused: expected an emulator." >&2
    exit 2
}
pkg=com.weepwood.yuquecapture.debug
runner="$pkg.test/com.weepwood.yuquecapture.ReliabilityRunner"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest "$@"
device_adb install -r app/build/outputs/apk/debug/app-debug.apk
device_adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
device_adb shell am instrument -w -r "$runner" > "$tmp/suite"
cat "$tmp/suite"
grep -q 'INSTRUMENTATION_CODE: -1' "$tmp/suite"
grep -q 'Reliability: .* passed' "$tmp/suite"

# Never guess whether the request was sent based on a sleep duration.
for phase in commit claim post git-draft git-commit git-post git-unknown; do
    device_adb shell am instrument -w -r -e interruption "$phase" "$runner" >"$tmp/$phase" 2>&1 &
    pid=$!
    i=0
    while ! grep -q "READY $phase" "$tmp/$phase"; do
        i=$((i+1))
        if [ "$i" -gt 200 ] || ! kill -0 "$pid" 2>/dev/null; then
            cat "$tmp/$phase" >&2
            echo "Missing checkpoint for $phase" >&2
            exit 1
        fi
        sleep 0.1
    done
    device_adb shell am force-stop "$pkg"
    wait "$pid" || true
    device_adb shell am instrument -w -r -e interruption "recover-$phase" "$runner" > "$tmp/recover"
    cat "$tmp/recover"
    grep -q "PASS recover-$phase" "$tmp/recover"
    grep -q 'INSTRUMENTATION_CODE: -1' "$tmp/recover"
done

if [ "${NOTES_GITHUB_SCALE:-0}" = 1 ]; then
    device_adb shell am instrument -w -r -e markdown-scale yes "$runner" > "$tmp/scale"
    cat "$tmp/scale"
    grep -q 'PASS markdown-scale' "$tmp/scale"
    grep -q 'INSTRUMENTATION_CODE: -1' "$tmp/scale"
fi
