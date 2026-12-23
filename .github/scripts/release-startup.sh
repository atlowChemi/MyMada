#!/usr/bin/env bash
set -euo pipefail
export ANDROID_SERIAL=emulator-5554
adb() { timeout --signal=TERM --kill-after=5 20 adb "$@"; }
input=${1:-baseline}
out=${2:-"$PWD/release-startup"}
mkdir -p "$out"
package=atlow.chemi.mymada
cleanup() {
  status=$?
  trap - EXIT
  set +e
  adb logcat -b all -d -v threadtime > "$out/logcat.txt"
  adb shell dumpsys window > "$out/windows.txt"
  if (( status != 0 )); then adb exec-out screencap -p > "$out/failure.png"; fi
  adb uninstall "$package" > "$out/uninstall.txt" 2>&1
  rm -f "$RUNNER_TEMP/startup-only.p12" "$RUNNER_TEMP/startup.apk" "$RUNNER_TEMP/startup.apk.idsig"
  rm -rf "$RUNNER_TEMP/startup-preferences"
  exit "$status"
}
trap cleanup EXIT
[[ -f "$RUNNER_TEMP/mymada-isolation-ready" ]]
adb root || true
timeout 60 adb wait-for-device
[[ $(adb shell id -u | tr -d '\r') == 0 ]]
adb shell 'iptables -w -I OUTPUT ! -o lo -j REJECT && ip6tables -w -I OUTPUT ! -o lo -j REJECT'
adb shell 'iptables -w -C OUTPUT ! -o lo -j REJECT && ip6tables -w -C OUTPUT ! -o lo -j REJECT'
if [[ -n ${EXPECT_PAGE_SIZE:-} ]]; then
  [[ $(adb shell getconf PAGE_SIZE | tr -d '\r') == "$EXPECT_PAGE_SIZE" ]]
fi
bash .github/scripts/emulator-health.sh preflight "$out/health"
adb shell settings put system font_scale 1.0
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
keytool -genkeypair -keystore "$RUNNER_TEMP/startup-only.p12" -storepass startup-only \
  -keypass startup-only -alias startup -keyalg RSA -keysize 2048 -validity 30 -dname 'CN=Disposable startup measurement'
"$ANDROID_HOME/build-tools/37.0.0/apksigner" sign --ks "$RUNNER_TEMP/startup-only.p12" \
  --ks-pass pass:startup-only --key-pass pass:startup-only \
  --out "$RUNNER_TEMP/startup.apk" "$input/app-release-unsigned.apk"
# Package installation can compile DEX on API24; it is not a short ADB query.
timeout --signal=TERM --kill-after=5 300 adb install --no-streaming "$RUNNER_TEMP/startup.apk"
adb shell appops set "$package" SYSTEM_ALERT_WINDOW allow
# Seed accepted onboarding state without shipping hooks or making release debuggable.
# This root-only fixture is confined to the disposable, firewalled emulator.
prefs="$RUNNER_TEMP/startup-preferences"
mkdir -p "$prefs"
cat > "$prefs/Settings.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><boolean name="oldU" value="true"/><boolean name="privacy" value="true"/><boolean name="Mapp" value="false"/><string name="lng">en</string></map>
XML
cat > "$prefs/rate_app.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><boolean name="dontshowagain" value="true"/></map>
XML
source .github/scripts/release-fixture-uid.sh
uid=$(release_fixture_uid "$package" "$out/fixture-identity")
adb shell mkdir -p "/data/user/0/$package/shared_prefs"
adb push "$prefs/." "/data/user/0/$package/shared_prefs/"
label=$(adb shell ls -Zd "/data/user/0/$package" | awk '{print $1}')
[[ $label == u:object_r:app_data_file:s0* ]]
# restorecon can retain a previous install's cached per-UID categories on API37.
# Use the freshly installed package directory's label, without relaxing SELinux.
adb shell "chown -R $uid:$uid /data/user/0/$package/shared_prefs && chcon -R $label /data/user/0/$package/shared_prefs"
[[ $(adb shell ls -Zd "/data/user/0/$package/shared_prefs/Settings.xml" | awk '{print $1}') == "$label" ]]
adb shell ls -lZd "/data/user/0/$package" "/data/user/0/$package/shared_prefs" "/data/user/0/$package/shared_prefs/Settings.xml" > "$out/fixture-labels.txt"
{
  git rev-parse HEAD
  sha256sum "$input/app-release-unsigned.apk" "$RUNNER_TEMP/startup.apk"
  cat "$input/toolchain.txt"
  adb shell getprop ro.build.fingerprint
  adb shell 'getconf PAGE_SIZE || echo PAGE_SIZE_UNAVAILABLE'
  adb shell dumpsys package "$package"
} > "$out/provenance.txt"
# Fix compilation mode where supported; API24 has no equivalent cmd package compile.
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
if (( api >= 26 )); then
  # Compiling the full release DEX is setup work, not a timed launch/short query.
  timeout --signal=TERM --kill-after=5 300 adb shell cmd package compile -f -m speed "$package" > "$out/compilation.txt"
  grep -q Success "$out/compilation.txt"
else
  echo 'API24 install-default compilation; no cross-API timing comparison' > "$out/compilation.txt"
fi
for i in 0 1 2 3 4 5; do
  # First pair warms disk/code paths and is retained but excluded from statistics.
  adb shell am start -W -S -n "$package/.HomePage" > "$out/home-$i.txt"
  adb shell dumpsys activity activities > "$out/home-$i-activities.txt"
  grep -E '(mResumedActivity|topResumedActivity).*atlow.chemi.mymada/.*HomePage' "$out/home-$i-activities.txt"
  adb shell am start -W -n "$package/.SettingsPage" > "$out/settings-$i.txt"
  adb shell dumpsys activity activities > "$out/settings-$i-activities.txt"
  grep -E '(mResumedActivity|topResumedActivity).*atlow.chemi.mymada/.*SettingsPage' "$out/settings-$i-activities.txt"
done
bash .github/scripts/emulator-health.sh postflight "$out/health"
if [[ $out == *-second ]]; then
  for lang in en he; do
    adb shell am force-stop "$package"
    if (( api >= 33 )); then
      adb shell cmd locale set-app-locales "$package" --user 0 --locales "$lang"
    else
      sed "s/>en</>$lang</" "$prefs/Settings.xml" > "$out/$lang.xml"
      dest="/data/user/0/$package/shared_prefs/Settings.xml"
      adb push "$out/$lang.xml" "$dest"
      adb shell "chown $uid:$uid $dest && chcon $label $dest"
    fi
    for scale in 1.0 1.5; do
      prefix="$out/home-$lang-$scale"
      adb shell settings put system font_scale "$scale"
      adb shell am start -W -S -n "$package/.HomePage" > "$prefix-launch.txt"
      adb shell uiautomator dump /data/local/tmp/home.xml
      adb pull /data/local/tmp/home.xml "$prefix.xml"
      adb shell dumpsys activity activities > "$prefix-activity.txt"
      adb shell settings get system font_scale > "$prefix-scale.txt"
      adb exec-out screencap -p > "$prefix.png"
    done
  done
  adb shell settings put system font_scale 1.0
fi
ruby .github/scripts/release-timings.rb "$out" > "$out/timings.json"
cat > "$out/README.txt" <<'NOTES'
Five measured pairs after one excluded warm-up pair, in fixed order.
Home: force-stopped process, retained fixture data, warm filesystem cache.
Settings: explicit Activity launch from resumed Home in the same process, not a timed drawer gesture.
ActivityManager TotalTime is launch/display timing, not fully interactive or backend-ready time.
English, portrait, 1.0 font, animations disabled, offline, disposable signed release APK.
API26+ uses speed compilation; API24 uses install-default. Compare same API/image/mode only.
Hosted software-rendered emulator measurements include host noise; no speed claim or pass/fail threshold.
Artifacts record all samples, median, range and population standard deviation.
NOTES
if [[ -n ${GITHUB_STEP_SUMMARY:-} ]]; then
  { echo '## Release launch timings (ms)'; echo '```json'; cat "$out/timings.json"; echo '```'; cat "$out/README.txt"; } >> "$GITHUB_STEP_SUMMARY"
fi
