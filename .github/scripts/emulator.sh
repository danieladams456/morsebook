#!/usr/bin/env bash
set -euo pipefail
sudo chmod a+rw /dev/kvm
sdkmanager "emulator" "$IMAGE"
mkdir -p "$ANDROID_AVD_HOME"
echo no | avdmanager create avd --name ci --package "$IMAGE" --device pixel_6
"$ANDROID_HOME/emulator/emulator" -avd ci -no-window -no-boot-anim -no-snapshot \
  -gpu software -feature -Vulkan > "$RUNNER_TEMP/emulator.log" 2>&1 &
emulator_pid=$!
boot_deadline=$((SECONDS + 360))
until [[ "$(timeout 5 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; do
  if ! kill -0 "$emulator_pid" 2>/dev/null || (( SECONDS >= boot_deadline )); then
    cat "$RUNNER_TEMP/emulator.log"
    exit 1
  fi
  sleep 2
done
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
adb shell settings put system font_scale 1.0
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable

# Notification sounds can take audio focus during the background playback test.
# On API 34, audio transaction 10 is adjustStreamVolume(stream, direction, flags, package).
if [[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" != 34 ]]; then
  echo "Verify the notification mute transaction for this emulator API level."
  exit 1
fi
# STREAM_NOTIFICATION=5, ADJUST_MUTE=-100, FLAG_ALLOW_RINGER_MODES=2.
adb shell service call audio 10 i32 5 i32 -100 i32 2 s16 com.android.shell
notification_volume=$(adb shell cmd media_session volume --stream 5 --get)
if ! grep -Fq 'volume is 0 in range' <<< "$notification_volume"; then
  echo "Failed to mute the emulator notification stream."
  echo "$notification_volume"
  exit 1
fi
