#!/usr/bin/env bash
set -euo pipefail
export ANDROID_SERIAL=emulator-5554
adb() { timeout --signal=TERM --kill-after=5 30 adb "$@"; }
source .github/scripts/release-fixture-uid.sh
out="$PWD/release-persistence"
scratch="$RUNNER_TEMP/release-persistence"
package=atlow.chemi.mymada
mkdir -p "$out" "$scratch"
cleanup() {
  status=$?
  trap - EXIT
  set +e
  adb logcat -b all -d -v threadtime > "$out/logcat.txt"
  adb exec-out screencap -p > "$out/final-screen.png"
  adb uninstall "$package" > "$out/uninstall.txt" 2>&1
  adb shell rm -f /data/local/tmp/release-persistence.xml
  rm -rf "$scratch"
  exit "$status"
}
trap cleanup EXIT
[[ $(adb shell id -u | tr -d '\r') == 0 ]]
adb shell 'iptables -w -C OUTPUT ! -o lo -j REJECT && ip6tables -w -C OUTPUT ! -o lo -j REJECT'
keytool -genkeypair -keystore "$scratch/key.p12" -storepass persistence-only -keypass persistence-only \
  -alias fixture -keyalg RSA -keysize 2048 -validity 30 -dname 'CN=Disposable release upgrade check'
for build in comparison baseline; do
  "$ANDROID_HOME/build-tools/37.0.0/apksigner" sign --ks "$scratch/key.p12" \
    --ks-pass pass:persistence-only --key-pass pass:persistence-only \
    --out "$scratch/$build.apk" "$build/app-release-unsigned.apk"
  sha256sum "$build/app-release-unsigned.apk" "$scratch/$build.apk" >> "$out/installed-hashes.txt"
done

exercise() {
  label=$1
  # Select the real Contractions feature, triggering its Gson read/write lifecycle.
  adb shell am start -W -S -n "$package/.UtillitiesAndTools" > "$out/$label-launch.txt"
  grep -q '^Status: ok' "$out/$label-launch.txt"
  adb shell uiautomator dump /data/local/tmp/release-persistence.xml
  adb pull /data/local/tmp/release-persistence.xml "$out/$label-ui.xml"
  grep -q 'Recover previous data?' "$out/$label-ui.xml"
  # A real pause persists the departure anchor; force-stop then proves disk persistence.
  adb shell am start -W -n "$package/.SettingsPage" > "$out/$label-pause.txt"
  grep -q '^Status: ok' "$out/$label-pause.txt"
  adb shell am force-stop "$package"
  adb pull "/data/user/0/$package/shared_prefs/Settings.xml" "$out/$label-preferences.xml"
  ruby .github/scripts/release-persistence.rb --check "$out/$label-preferences.xml" "$kind" > "$out/$label-checked.json"
}

for kind in native rn saved; do
  # Test both old-release -> narrowed-release upgrades and fresh narrowed imports.
  for initial in comparison baseline; do
    timeout --signal=TERM --kill-after=5 300 adb install --no-streaming "$scratch/$initial.apk"
    adb shell appops set "$package" SYSTEM_ALERT_WINDOW allow
    ruby .github/scripts/release-persistence.rb --fixture "$kind" > "$scratch/Settings.xml"
    uid=$(release_fixture_uid "$package" "$out/$kind-$initial-identity")
    adb shell mkdir -p "/data/user/0/$package/shared_prefs"
    adb push "$scratch/Settings.xml" "/data/user/0/$package/shared_prefs/Settings.xml"
    label=$(adb shell ls -Zd "/data/user/0/$package" | awk '{print $1}')
    [[ $label == u:object_r:app_data_file:s0* ]]
    adb shell "chown -R $uid:$uid /data/user/0/$package/shared_prefs && chcon -R $label /data/user/0/$package/shared_prefs"
    [[ $(adb shell ls -Zd "/data/user/0/$package/shared_prefs/Settings.xml" | awk '{print $1}') == "$label" ]]
    adb shell ls -lZd "/data/user/0/$package" "/data/user/0/$package/shared_prefs/Settings.xml" > "$out/$kind-$initial-labels.txt"
    exercise "$kind-$initial-first"
    if [[ $initial == comparison ]]; then
      timeout --signal=TERM --kill-after=5 300 adb install --no-streaming -r "$scratch/baseline.apk"
      exercise "$kind-upgraded"
    fi
    exercise "$kind-$initial-cold"
    if [[ $kind == saved && $initial == baseline ]]; then
      # Exercise framework/SDK initialization through actual optimized activities.
      # Offline entry checks do not substitute for successful backend operations.
      for activity in HomePage SettingsPage InfoActivityKt PrivacyActivity contactChatActivity codeRequest codeC; do
        adb shell am start -W -S -n "$package/.$activity" > "$out/entry-$activity.txt"
        grep -q '^Status: ok' "$out/entry-$activity.txt"
        adb shell dumpsys activity activities > "$out/entry-$activity-activities.txt"
        grep -E "(mResumedActivity|topResumedActivity).*$package/.*$activity" "$out/entry-$activity-activities.txt"
        adb shell uiautomator dump /data/local/tmp/release-persistence.xml
        adb pull /data/local/tmp/release-persistence.xml "$out/entry-$activity-ui.xml"
      done
      bash .github/scripts/release-features.sh
    fi
    adb uninstall "$package"
  done
done
if [[ ${CHANNEL_ORDER_EVIDENCE:-false} == true ]]; then
  bash .github/scripts/release-channel-orders.sh "$scratch/baseline.apk"
fi
adb shell rm -f /data/local/tmp/release-persistence.xml
adb logcat -b crash -d -v brief > "$out/crashes.txt"
if grep -F 'Process: atlow.chemi.mymada,' "$out/crashes.txt"; then
  echo 'Optimized app crashed during release checks' >&2
  exit 1
fi
bash .github/scripts/emulator-health.sh postflight "$out/health"
