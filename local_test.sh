#!/usr/bin/env bash
set -eu

./gradlew check --continue

avd=medium_phone
export ANDROID_SERIAL=emulator-5554

devices=$(adb devices)
if [[ $'\n'"$devices" == *$'\n'"$ANDROID_SERIAL"$'\t'* ]]; then
    printf 'Stop the existing emulator at %s before running this script.\n' "$ANDROID_SERIAL" >&2
    exit 1
fi

trap 'android emulator stop "$avd" || true' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

android emulator start "$avd"
running_avd=$(adb -s "$ANDROID_SERIAL" emu avd name)
running_avd=${running_avd%%$'\n'*}
if [[ ${running_avd%$'\r'} != "$avd" ]]; then
    printf 'Expected %s at %s.\n' "$avd" "$ANDROID_SERIAL" >&2
    exit 1
fi

./gradlew :app:connectedDebugAndroidTest
./gradlew :app:installDebug
maestro --device "$ANDROID_SERIAL" test .maestro/
