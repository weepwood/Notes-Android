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
# Pin jsoup for the JVM-only parser tests as well as the Android build.
cache_base="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/org.jsoup/jsoup/1.18.3"
cached=""
if [ -d "$cache_base" ]; then
    cached=$(find "$cache_base" -type f -name 'jsoup-1.18.3.jar' -print -quit)
fi
if [ -n "$cached" ]; then
    cp "$cached" "$tmp/jsoup.jar"
else
    curl -fsSL --max-time 30 https://repo.maven.apache.org/maven2/org/jsoup/jsoup/1.18.3/jsoup-1.18.3.jar -o "$tmp/jsoup.jar"
fi
printf '%s  %s\n' 5be1ccd3228ae5fd6eed1bd6d827bac2bc65b91c20e9957d16ea65f739f15302 "$tmp/jsoup.jar" | shasum -a 256 -c -
cp="$tmp/jsoup.jar:$gd/lib/kotlin-stdlib-1.9.24.jar:$gd/lib/junit-4.13.2.jar:$gd/lib/hamcrest-core-1.3.jar"
package=com.weepwood.yuquecapture
main=app/src/main/java/com/weepwood/yuquecapture
tests=app/src/test/java/com/weepwood/yuquecapture
set --
for source in SyncPolicy SyncDrain SyncOverview UpdatePolicy AccountPolicy NoteText NoteSections \
              DraftState NoteChanges RemotePresence FeedModel SheetDrag BackupCodec ArchiveWrite FeedPullGesture; do
    set -- "$@" "$main/$source.kt"
done
set -- "$@" "$main/github/GitMarkdown.kt" "$main/github/GitPlan.kt" "$main/github/GitReading.kt"
java -cp "$gd/lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
    -jvm-target 17 -classpath "$cp" -d "$tmp/core.jar" "$@" "$tests"/*.kt
# Keep test discovery aligned with Gradle as more policy test files are added.
set --
for test_source in "$tests"/*Test.kt; do
    name=${test_source##*/}
    set -- "$@" "$package.${name%.kt}"
done
java -cp "$tmp/core.jar:$cp" org.junit.runner.JUnitCore "$@"
