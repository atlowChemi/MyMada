#!/usr/bin/env bash
set -euo pipefail
out=${1:?Missing evidence directory}
mkdir -p "$out"
exec > >(tee "$out/reset.log") 2>&1
adb() { timeout --signal=TERM --kill-after=5 30 adb "$@"; }

# No reboot and no health-history clearing. A core crash in any prior group
# still fails preflight. Uninstall removes permissions, channels, locale, jobs,
# alarms, services, providers, preferences and pending intents for our fixtures.
for package in atlow.chemi.mymada.debug.test atlow.chemi.mymada.debug atlow.mymadaadmin; do
  installed=$(adb shell pm list packages "$package" | tr -d '\r')
  if grep -qx "package:$package" <<< "$installed"; then
    adb uninstall "$package"
  fi
done
adb shell 'rm -rf /sdcard/ci-video /sdcard/ci-stop /sdcard/Android/data/atlow.chemi.mymada.debug /sdcard/Music/mymada-ci-external.mp3'
adb shell settings delete secure enabled_notification_listeners
adb shell wm size reset
adb shell wm density reset
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
adb shell settings put system font_scale 1.0
if (( $(adb shell getprop ro.build.version.sdk | tr -d '\r') >= 29 )); then
  adb shell wm user-rotation free
  adb shell wm fixed-to-user-rotation default
  adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton
fi
adb shell input keyevent KEYCODE_HOME
bash .github/scripts/emulator-health.sh preflight "$out/reset-health"
