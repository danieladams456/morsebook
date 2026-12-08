#!/usr/bin/env bash
set -eu

./gradlew check --continue
./gradlew :app:testDebugScreenshotTestDefaultTestSuite
if [[ $(maestro --version) != 2.13.0 ]]; then
    printf 'Use Maestro 2.13.0 for the installed-app journeys.\n' >&2
    exit 1
fi

if [[ -z ${ANDROID_SERIAL:-} ]]; then
    avd=morsebook-pixel6-api34
    export ANDROID_SERIAL=emulator-5554
    devices=$(adb devices)
    if [[ $'\n'"$devices" == *$'\n'"$ANDROID_SERIAL"$'\t'* ]]; then
        printf 'Set ANDROID_SERIAL=%s to use the running emulator, or stop it first.\n' "$ANDROID_SERIAL" >&2
        exit 1
    fi
    trap 'android emulator stop "$avd" || true' EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM
    android emulator start "$avd"
    running_avd=$(adb emu avd name)
    running_avd=${running_avd%%$'\n'*}
    if [[ ${running_avd%$'\r'} != "$avd" ]]; then
        printf 'Expected %s at %s.\n' "$avd" "$ANDROID_SERIAL" >&2
        exit 1
    fi
fi

if [[ $ANDROID_SERIAL != emulator-* ]]; then
    printf 'Use a disposable emulator for this suite.\n' >&2
    exit 1
fi
export ANDROID_SERIAL
if [[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') != 34 ]] ||
    [[ $(adb shell wm size | tr -d '\r') != 'Physical size: 1080x2400' ]] ||
    [[ $(adb shell wm density | tr -d '\r') != 'Physical density: 420' ]]; then
    printf 'Use the Pixel 6 API 34 emulator profile at 1080x2400 and 420 dpi.\n' >&2
    exit 1
fi
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
adb shell settings put system font_scale 1.0
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
# Match CI's mute of the notification stream on API 34.
adb shell service call audio 10 i32 5 i32 -100 i32 2 s16 com.android.shell

mkdir -p build/device-evidence
if adb shell pm path com.github.danieladams456.morsebook >/dev/null; then
    adb shell pm clear com.github.danieladams456.morsebook
fi
./gradlew :app:connectedDebugAndroidTest
python3 app/tools/verify_audio_fixture.py build/device-evidence/ae-t.wav \
    > build/device-evidence/audio.txt
if adb shell pm path com.github.danieladams456.morsebook >/dev/null; then
    adb uninstall com.github.danieladams456.morsebook
fi
./gradlew :app:installDebug
python3 app/src/deviceTest/process_loss.py adb "$ANDROID_SERIAL" > build/device-evidence/process-loss.txt
maestro --device "$ANDROID_SERIAL" test --format junit --output build/maestro.xml \
    --test-output-dir build/maestro-results .maestro/
