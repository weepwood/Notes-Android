#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. ./scripts/android-env.sh
exec ./gradlew --no-daemon "$@"
