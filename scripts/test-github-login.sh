#!/bin/sh
# Android APK ↔ real TLS ↔ local Node broker ↔ simulated GitHub grants. No accounts required.
set -eu
cd "$(dirname "$0")/.."
. ./scripts/android-env.sh
case "${ANDROID_SERIAL:-}" in emulator-*) ;; *) echo "Select a disposable emulator." >&2; exit 2 ;; esac
device_adb() { adb -s "$ANDROID_SERIAL" "$@"; }
[ "$(device_adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ]
tmp=$(mktemp -d)
umask 077
mapped=""
pid=""
cleanup() {
    if [ -n "$mapped" ]; then device_adb reverse --remove "tcp:$mapped" >/dev/null 2>&1 || true; fi
    if [ -n "$pid" ]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
    rm -rf "$tmp"
}
trap cleanup EXIT
pkg=com.weepwood.yuquecapture.debug
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest "$@"
device_adb install -r app/build/outputs/apk/debug/app-debug.apk
device_adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj '/CN=Notes loopback test' \
    -addext 'subjectAltName=IP:127.0.0.1' -keyout "$tmp/key.pem" -out "$tmp/cert.pem" 2>"$tmp/tls"
cert=$(openssl x509 -in "$tmp/cert.pem" -outform der | openssl base64 -A)
node scripts/github-test-broker.mjs "$tmp" &
pid=$!
i=0
while [ ! -s "$tmp/port" ]; do
    kill -0 "$pid"
    i=$((i+1)); [ "$i" -lt 100 ] || exit 1
    sleep 0.1
done
port=$(cat "$tmp/port")
device_adb reverse --no-rebind "tcp:$port" "tcp:$port"
mapped=$port
device_adb shell am instrument -w -r -e oauth-port "$port" -e oauth-cert "$cert" \
    "$pkg.test/com.weepwood.yuquecapture.ReliabilityRunner" >"$tmp/test"
cat "$tmp/test"
grep -q 'PASS oauth-loopback' "$tmp/test"
grep -q 'INSTRUMENTATION_CODE: -1' "$tmp/test"
