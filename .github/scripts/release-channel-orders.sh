#!/usr/bin/env bash
# Opt-in evidence on the existing disposable release emulator; no production hooks.
set -euo pipefail
export ANDROID_SERIAL=emulator-5554
adb() { timeout --signal=TERM --kill-after=5 30 adb "$@"; }
source .github/scripts/release-fixture-uid.sh
apk=$1
package=atlow.chemi.mymada
listener="$package/$package.NotificationService"
out="$PWD/release-channel-orders"
mkdir -p "$out"
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
if (( api < 27 )); then
  echo 'Channel order evidence requires channels and cmd notification listener control (API27+).' > "$out/skipped.txt"
  exit
fi
[[ $(adb shell id -u | tr -d '\r') == 0 ]]
adb shell 'iptables -w -C OUTPUT ! -o lo -j REJECT && ip6tables -w -C OUTPUT ! -o lo -j REJECT'
installed=false
remove_fixture() {
  adb shell cmd notification disallow_listener "$listener"
  local deadline=$((SECONDS + 15))
  while :; do
    adb shell dumpsys activity services "$listener" > "$out/listener-stop.txt"
    grep -q '(nothing)' "$out/listener-stop.txt" && break
    if (( SECONDS >= deadline )); then echo 'Listener did not unbind' >&2; return 1; fi
    sleep 0.2
  done
  adb shell am force-stop "$package"
  adb uninstall "$package"
  installed=false
}
cleanup() {
  status=$?
  trap - EXIT
  set +e
  adb logcat -b all -d -v threadtime > "$out/logcat.txt"
  adb shell dumpsys notification --noredact > "$out/final-notifications.txt"
  if [[ $installed == true ]]; then remove_fixture || status=1; fi
  exit "$status"
}
trap cleanup EXIT
cat > "$out/Settings.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><boolean name="oldU" value="true"/><boolean name="privacy" value="true"/><boolean name="Mapp" value="true"/><string name="lng">en</string></map>
XML
for order in 'home detection metro' 'detection home metro' 'metro detection home'; do
  first=${order%% *}
  timeout --signal=TERM --kill-after=5 300 adb install --no-streaming "$apk"
  installed=true
  uid=$(release_fixture_uid "$package" "$out/$first-identity")
  adb shell appops set "$package" SYSTEM_ALERT_WINDOW allow
  if (( api >= 33 )); then adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS; fi
  adb shell mkdir -p "/data/user/0/$package/shared_prefs"
  adb push "$out/Settings.xml" "/data/user/0/$package/shared_prefs/Settings.xml"
  label=$(adb shell ls -Zd "/data/user/0/$package" | awk '{print $1}')
  [[ $label == u:object_r:app_data_file:s0* ]]
  adb shell "chown -R $uid:$uid /data/user/0/$package/shared_prefs && chcon -R $label /data/user/0/$package/shared_prefs"
  [[ $(adb shell ls -Zd "/data/user/0/$package/shared_prefs/Settings.xml" | awk '{print $1}') == "$label" ]]
  adb shell dumpsys notification --noredact > "$out/$first-before.txt"
  # Each order follows a real uninstall/install, never channel delete/recreate.
  if grep -q "mId='runInBg'" "$out/$first-before.txt"; then
    echo 'Fresh install still has runInBg; cannot establish first-entry defaults' >&2
    exit 1
  fi
  for entry in $order; do
    case "$entry" in
      home) adb shell am start -W -n "$package/.HomePage" > "$out/$first-$entry-launch.txt"
        grep -q '^Status: ok' "$out/$first-$entry-launch.txt" ;;
      detection) adb shell cmd notification allow_listener "$listener" ;;
      metro) adb shell am start-foreground-service -n "$package/.recieversAndServices.MetroService" > "$out/$first-$entry-launch.txt" ;;
    esac
    deadline=$((SECONDS + 15))
    while :; do
      adb shell dumpsys notification --noredact > "$out/$first-$entry-notifications.txt"
      case "$entry" in
        home) pattern="mId='runInBg'" ;;
        detection) pattern="pkg=$package .*id=78 " ;;
        metro) pattern="pkg=$package .*id=13 " ;;
      esac
      grep -Eq "$pattern" "$out/$first-$entry-notifications.txt" && break
      if (( SECONDS >= deadline )); then echo "Missing $first/$entry channel or notification" >&2; exit 1; fi
      sleep 0.2
    done
    channel=$(grep "NotificationChannel{mId='runInBg'" "$out/$first-$entry-notifications.txt" | tail -n 1)
    [[ $channel == *'mImportance=2,'* && $channel == *'mSound=null,'* &&
       $channel == *'mDescription=hasDescription '* && $channel == *'mVibrationEnabled=false,'* ]] || {
      echo "Inconsistent background defaults after $first/$entry: $channel" >&2
      exit 1
    }
    adb shell dumpsys activity services "$package" > "$out/$first-$entry-services.txt"
  done
  if [[ $first == metro ]]; then
    # A real Settings UI change marks importance as user-owned, unlike app registration.
    adb shell am start -W -a android.settings.CHANNEL_NOTIFICATION_SETTINGS \
      --es android.provider.extra.APP_PACKAGE "$package" \
      --es android.provider.extra.CHANNEL_ID runInBg > "$out/user-settings-launch.txt"
    grep -q '^Status: ok' "$out/user-settings-launch.txt"
    adb shell uiautomator dump /data/local/tmp/channel-settings.xml
    adb pull /data/local/tmp/channel-settings.xml "$out/user-settings-before.xml"
    coordinates=$(ruby .github/scripts/release-ui.rb --single-checked-switch "$out/user-settings-before.xml")
    read -r x y <<< "$coordinates"
    adb shell input tap "$x" "$y"
    deadline=$((SECONDS + 15))
    while :; do
      adb shell dumpsys notification --noredact > "$out/user-blocked-notifications.txt"
      channel=$(grep "NotificationChannel{mId='runInBg'" "$out/user-blocked-notifications.txt" | tail -n 1)
      if [[ $channel == *'mImportance=0,'* ]] && [[ $channel =~ mUserLockedFields=([1-9][0-9]*), ]]; then break; fi
      if (( SECONDS >= deadline )); then echo 'Settings did not establish a user-blocked channel' >&2; exit 1; fi
      sleep 0.2
    done
    adb shell am start -W -n "$package/.HomePage" > "$out/user-blocked-home-launch.txt"
    grep -q '^Status: ok' "$out/user-blocked-home-launch.txt"
    # Observe a new foreground start so the final snapshot cannot precede registration.
    adb shell am startservice -n "$package/.recieversAndServices.MetroService" \
      -a metronome.stop > "$out/user-blocked-metro-stop-request.txt"
    deadline=$((SECONDS + 15))
    while :; do
      adb shell dumpsys activity services "$package/$package.recieversAndServices.MetroService" > "$out/user-blocked-metro-stopped.txt"
      grep -q '(nothing)' "$out/user-blocked-metro-stopped.txt" && break
      if (( SECONDS >= deadline )); then echo 'Metronome did not stop' >&2; exit 1; fi
      sleep 0.2
    done
    adb shell am start-foreground-service -n "$package/.recieversAndServices.MetroService" > "$out/user-blocked-metro-launch.txt"
    deadline=$((SECONDS + 15))
    while :; do
      adb shell dumpsys activity services "$package/$package.recieversAndServices.MetroService" > "$out/user-blocked-metro-started.txt"
      grep -q 'isForeground=true' "$out/user-blocked-metro-started.txt" && break
      if (( SECONDS >= deadline )); then echo 'Metronome did not enter foreground' >&2; exit 1; fi
      sleep 0.2
    done
    adb shell dumpsys notification --noredact > "$out/user-blocked-after-registration.txt"
    channel=$(grep "NotificationChannel{mId='runInBg'" "$out/user-blocked-after-registration.txt" | tail -n 1)
    [[ $channel == *'mImportance=0,'* && $channel =~ mUserLockedFields=([1-9][0-9]*), ]]
    adb shell rm -f /data/local/tmp/channel-settings.xml
  fi
  remove_fixture
done
adb logcat -b crash -d > "$out/crashes.txt"
if grep -F "Process: $package," "$out/crashes.txt"; then exit 1; fi
