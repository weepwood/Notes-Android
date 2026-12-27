#!/bin/sh
# Source from the project root. Prefer an existing JDK/SDK on CI and local machines.
notes_is_supported_jdk() {
    [ -x "$1/bin/javac" ] && [ -r "$1/release" ] &&
        grep -Eq '^JAVA_VERSION="(17|21)([.+-]|")' "$1/release"
}

# An unversioned Homebrew JDK may be newer than the pinned Gradle wrapper supports.
# Leave other toolchains alone when no project-compatible installation is available.
if [ -z "${JAVA_HOME:-}" ] || ! notes_is_supported_jdk "$JAVA_HOME"; then
    for notes_jdk in /opt/homebrew/opt/openjdk@21 /opt/homebrew/opt/openjdk@17 \
                     /usr/local/opt/openjdk@21 /usr/local/opt/openjdk@17; do
        notes_jdk_home="$notes_jdk/libexec/openjdk.jdk/Contents/Home"
        if notes_is_supported_jdk "$notes_jdk_home"; then
            export JAVA_HOME="$notes_jdk_home"
            break
        fi
    done
    unset notes_jdk notes_jdk_home
fi
unset -f notes_is_supported_jdk
if [ -n "${JAVA_HOME:-}" ]; then PATH="$JAVA_HOME/bin:$PATH"; fi

if [ -z "${ANDROID_HOME:-}" ]; then
    ANDROID_HOME="${ANDROID_SDK_ROOT:-}"
    if [ -z "$ANDROID_HOME" ] && [ -f local.properties ]; then
        ANDROID_HOME=$(sed -n 's/^sdk\.dir=//p' local.properties | head -1)
    fi
    if [ -z "$ANDROID_HOME" ]; then
        case "$(uname -s)" in
            Darwin) ANDROID_HOME="$HOME/Library/Android/sdk" ;;
            *) ANDROID_HOME="$HOME/Android/Sdk" ;;
        esac
    fi
fi
export ANDROID_HOME
export ANDROID_SDK_ROOT="$ANDROID_HOME"
# Avoid expanding an unmatched glob when this file is sourced from zsh before
# installing the SDK. JVM-only tests also use this script to locate the JDK.
notes_tools="$ANDROID_HOME/cmdline-tools"
notes_manager="$notes_tools/latest/bin/sdkmanager"
if [ ! -x "$notes_manager" ] && [ -d "$notes_tools" ]; then
    notes_manager="$notes_tools/19.0/bin/sdkmanager"
    if [ ! -x "$notes_manager" ]; then
        notes_manager=$(find "$notes_tools" -maxdepth 3 -path '*/bin/sdkmanager' -print -quit)
    fi
fi
if [ -x "$notes_manager" ]; then PATH="${notes_manager%/*}:$PATH"; fi
unset notes_manager notes_tools
export PATH="$ANDROID_HOME/platform-tools:$PATH"
