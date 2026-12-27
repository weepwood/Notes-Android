#!/bin/sh
# Interactive: read and decide whether to accept the Android SDK license yourself.
set -eu
cd "$(dirname "$0")/.."
. ./scripts/android-env.sh
sdkmanager --sdk_root="$ANDROID_HOME" --licenses
sdkmanager --sdk_root="$ANDROID_HOME" "platform-tools" "platforms;android-35" "build-tools;35.0.0"
test -f "$ANDROID_HOME/platforms/android-35/android.jar"
test -x "$ANDROID_HOME/platform-tools/adb"
if [ ! -e local.properties ]; then
    printf 'sdk.dir=%s\n' "$ANDROID_HOME" > local.properties
elif ! grep -q '^sdk\.dir=' local.properties; then
    printf '\nsdk.dir=%s\n' "$ANDROID_HOME" >> local.properties
elif ! grep -Fxq "sdk.dir=$ANDROID_HOME" local.properties; then
    echo "Preserved existing sdk.dir in local.properties. It differs from ANDROID_HOME." >&2
fi
echo "Android SDK ready."
