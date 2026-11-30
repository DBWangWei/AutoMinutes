#!/bin/sh
set -eu
task_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
task_tools=${AUTOMINUTES_TOOLCHAIN:-/tmp/autominutes-toolchain}
# Use already provisioned temporary tools in this workspace session when available.
if [ -z "${JAVA_HOME:-}" ] && [ -d "$task_tools/java/amazon-corretto-17.jdk/Contents/Home" ]; then
  export JAVA_HOME="$task_tools/java/amazon-corretto-17.jdk/Contents/Home"
fi
if [ -z "${ANDROID_HOME:-}" ] && [ -d "$task_tools/sdk/platforms/android-35" ]; then
  export ANDROID_HOME="$task_tools/sdk"
fi
export GRADLE_USER_HOME=${GRADLE_USER_HOME:-"$task_root/.cache/gradle"}
export ANDROID_USER_HOME=${ANDROID_USER_HOME:-"$task_root/.cache/android"}
mkdir -p "$GRADLE_USER_HOME" "$ANDROID_USER_HOME"
cd "$task_root/android"
if [ "$#" -eq 0 ]; then set -- :app:assembleDebug :app:testDebugUnitTest :app:lintDebug; fi
if [ -x "$task_tools/gradle-8.9/bin/gradle" ]; then
  exec "$task_tools/gradle-8.9/bin/gradle" --no-daemon --no-watch-fs "$@"
fi
exec ./gradlew --no-daemon "$@"
