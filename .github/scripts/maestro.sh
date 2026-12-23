#!/usr/bin/env bash
set -euo pipefail
curl --fail --location --retry 3 -o "$RUNNER_TEMP/maestro.zip" \
  https://github.com/mobile-dev-inc/Maestro/releases/download/cli-2.13.0/maestro.zip
echo "ccc536679ed35e3a84b7e9e5c364f2371204c291fb331fec8c00e3e496dda5ff  $RUNNER_TEMP/maestro.zip" | sha256sum --check
unzip -q "$RUNNER_TEMP/maestro.zip" -d "$RUNNER_TEMP/maestro-cli"
./gradlew -PdeviceFixtures :app:installDebug :app:verifyDebugCatalog
mkdir -p build/device-evidence
{
  git rev-parse HEAD
  sha256sum app/build/outputs/apk/debug/app-debug.apk
  adb shell wm size
  adb shell wm density
  adb shell settings get system font_scale
  adb shell settings get system user_rotation
  "$RUNNER_TEMP/maestro-cli/maestro/bin/maestro" --version
} > build/device-evidence/debug-build.txt
"$RUNNER_TEMP/maestro-cli/maestro/bin/maestro" --device "$(adb get-serialno)" test \
  --format junit --output build/maestro.xml --debug-output build/maestro-debug \
  --test-output-dir build/maestro-results "$1" || {
    adb exec-out screencap -p > build/device-evidence/maestro-failure.png
    adb shell uiautomator dump /sdcard/morsebook-maestro.xml &&
      adb pull /sdcard/morsebook-maestro.xml build/device-evidence/ || true
    exit 1
  }
