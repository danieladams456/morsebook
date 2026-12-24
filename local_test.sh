#!/usr/bin/env bash
set -eu

options=()
if [[ $# == 1 && $1 == --host-only ]]; then
    options+=(--offline)
elif [[ $# != 0 ]]; then
    echo "Usage: $0 [--host-only]" >&2
    exit 2
fi

for stage in fixtures checks screenshots; do
    ./tools/host-checks.sh "${options[@]}" "$stage"
done
if [[ $# == 1 ]]; then
    exit 0
fi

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
devices=$(adb devices -l)
transport=$(awk -v serial="$ANDROID_SERIAL" '$1 == serial && $2 == "device" {
    for (i = 3; i <= NF; i++) {
        if ($i ~ /^transport_id:[0-9]+$/) {
            sub(/^transport_id:/, "", $i)
            print $i
        }
    }
}' <<< "$devices")
if [[ ! $transport =~ ^[0-9]+$ ]]; then
    printf 'No active ADB transport for %s.\n' "$ANDROID_SERIAL" >&2
    exit 1
fi
device_adb=(adb -t "$transport")
boot_id=$("${device_adb[@]}" shell cat /proc/sys/kernel/random/boot_id)
if [[ ! $boot_id =~ ^[0-9a-f-]{36}$ ]]; then
    printf 'Could not verify the emulator boot ID.\n' >&2
    exit 1
fi
if [[ $("${device_adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r') != 34 ]] ||
    [[ $("${device_adb[@]}" shell wm size | tr -d '\r') != 'Physical size: 1080x2400' ]] ||
    [[ $("${device_adb[@]}" shell wm density | tr -d '\r') != 'Physical density: 420' ]]; then
    printf 'Use the Pixel 6 API 34 emulator profile at 1080x2400 and 420 dpi.\n' >&2
    exit 1
fi
"${device_adb[@]}" shell settings put system accelerometer_rotation 0
"${device_adb[@]}" shell settings put system user_rotation 0
"${device_adb[@]}" shell settings put system font_scale 1.0
"${device_adb[@]}" shell settings put global window_animation_scale 0
"${device_adb[@]}" shell settings put global transition_animation_scale 0
"${device_adb[@]}" shell settings put global animator_duration_scale 0
"${device_adb[@]}" shell cmd connectivity airplane-mode enable
"${device_adb[@]}" shell svc wifi disable
"${device_adb[@]}" shell input keyevent KEYCODE_WAKEUP
"${device_adb[@]}" shell wm dismiss-keyguard
# Match CI's mute of the notification stream on API 34.
"${device_adb[@]}" shell service call audio 10 i32 5 i32 -100 i32 2 s16 com.android.shell

reset_app() {
    local package=com.github.danieladams456.morsebook
    # Check inside the same device shell in case an ADB server restart reused the transport ID.
    "${device_adb[@]}" shell "
        if [ \"\$(cat /proc/sys/kernel/random/boot_id)\" != '$boot_id' ]; then
            echo 'Emulator changed during the test run.' >&2
            exit 1
        fi
        if pm path '$package' >/dev/null; then
            pm $1 '$package'
        fi
    "
}

mkdir -p build/device-evidence
reset_app clear
./gradlew :app:connectedDebugAndroidTest
python3 app/tools/verify_audio_fixture.py build/device-evidence/ae-t.wav \
    > build/device-evidence/audio.txt
reset_app uninstall
./gradlew -PdeviceFixtures :app:installDebug :app:verifyDebugCatalog
python3 app/src/deviceTest/process_loss.py adb "$ANDROID_SERIAL" > build/device-evidence/process-loss.txt
maestro --device "$ANDROID_SERIAL" test --format junit --output build/maestro.xml \
    --test-output-dir build/maestro-results .maestro/
