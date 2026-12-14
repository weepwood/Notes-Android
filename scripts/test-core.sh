#!/bin/sh
# SDK-independent tests using the Kotlin compiler and JUnit shipped with pinned Gradle.
set -eu
cd "$(dirname "$0")/.."
. ./scripts/android-env.sh
./gradlew --version >/dev/null
gd=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/wrapper/dists/gradle-8.10.2-bin" -type d -name gradle-8.10.2 | head -1)
test -n "$gd"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cp="$gd/lib/kotlin-stdlib-1.9.24.jar:$gd/lib/junit-4.13.2.jar:$gd/lib/hamcrest-core-1.3.jar"
java -cp "$gd/lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath "$cp" -d "$tmp/core.jar" \
  app/src/main/java/com/weepwood/yuquecapture/SyncPolicy.kt \
  app/src/test/java/com/weepwood/yuquecapture/SyncPolicyTest.kt \
  app/src/main/java/com/weepwood/yuquecapture/UpdatePolicy.kt \
  app/src/test/java/com/weepwood/yuquecapture/UpdatePolicyTest.kt
java -cp "$tmp/core.jar:$cp" org.junit.runner.JUnitCore com.weepwood.yuquecapture.SyncPolicyTest com.weepwood.yuquecapture.UpdatePolicyTest
