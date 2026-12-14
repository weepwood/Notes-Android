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
curl -fsSL --max-time 30 https://repo.maven.apache.org/maven2/org/jsoup/jsoup/1.18.3/jsoup-1.18.3.jar -o "$tmp/jsoup.jar"
printf '%s  %s\n' 0fb42d6cc9898ced4b73175eac49c61a40f35325 "$tmp/jsoup.jar" | shasum -a 1 -c -
cp="$tmp/jsoup.jar:$gd/lib/kotlin-stdlib-1.9.24.jar:$gd/lib/junit-4.13.2.jar:$gd/lib/hamcrest-core-1.3.jar"
java -cp "$gd/lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath "$cp" -d "$tmp/core.jar" \
  app/src/main/java/com/weepwood/yuquecapture/SyncPolicy.kt \
  app/src/test/java/com/weepwood/yuquecapture/SyncPolicyTest.kt \
  app/src/main/java/com/weepwood/yuquecapture/UpdatePolicy.kt \
  app/src/test/java/com/weepwood/yuquecapture/UpdatePolicyTest.kt \
  app/src/main/java/com/weepwood/yuquecapture/NoteText.kt \
  app/src/test/java/com/weepwood/yuquecapture/NoteTextTest.kt \
  app/src/main/java/com/weepwood/yuquecapture/SyncDrain.kt \
  app/src/test/java/com/weepwood/yuquecapture/SyncDrainTest.kt \
  app/src/main/java/com/weepwood/yuquecapture/DraftState.kt \
  app/src/test/java/com/weepwood/yuquecapture/DraftStateTest.kt \
  app/src/main/java/com/weepwood/yuquecapture/NoteChanges.kt \
  app/src/test/java/com/weepwood/yuquecapture/NoteChangesTest.kt \
  app/src/main/java/com/weepwood/yuquecapture/RemotePresence.kt \
  app/src/test/java/com/weepwood/yuquecapture/RemotePresenceTest.kt \
  app/src/main/java/com/weepwood/yuquecapture/FeedModel.kt \
  app/src/test/java/com/weepwood/yuquecapture/FeedModelTest.kt \
  app/src/main/java/com/weepwood/yuquecapture/SheetDrag.kt \
  app/src/test/java/com/weepwood/yuquecapture/SheetDragTest.kt
java -cp "$tmp/core.jar:$cp" org.junit.runner.JUnitCore com.weepwood.yuquecapture.SyncPolicyTest com.weepwood.yuquecapture.UpdatePolicyTest com.weepwood.yuquecapture.NoteTextTest com.weepwood.yuquecapture.FeedModelTest com.weepwood.yuquecapture.NoteChangesTest com.weepwood.yuquecapture.DraftStateTest com.weepwood.yuquecapture.SyncDrainTest com.weepwood.yuquecapture.RemotePresenceTest com.weepwood.yuquecapture.SheetDragTest
