#!/usr/bin/env bash
# Called with the candidate still installed by release-persistence.sh.
set -euo pipefail
listener_pattern() {
  printf 'ComponentInfo\\{%s\\} \\(user 0\\): android[.]service[.]notification[.]INotificationListener' "${1//./[.]}"
}
if [[ ${1:-} == --self-test ]]; then
  component=atlow.chemi.mymada/atlow.chemi.mymada.NotificationService
  pattern=$(listener_pattern "$component")
  # API24 and API37 live-service entries, not the approved-component list.
  for suffix in '' ' (sc=83fe02a)'; do
    grep -Eq "$pattern" <<< "ComponentInfo{$component} (user 0): android.service.notification.INotificationListener\$Stub\$Proxy@4a1408c$suffix"
  done
  for pending in "ComponentInfo{$component}" "ServiceRecord{123 u0 $component}" \
    "ComponentInfo{atlow.chemi.mymada/atlow.chemi.mymada.recieversAndServices.NotificationService} (user 0): android.service.notification.INotificationListener"; do
    if grep -Eq "$pattern" <<< "$pending"; then echo "Accepted unconnected/wrong listener: $pending" >&2; exit 1; fi
  done
  echo 'Release listener readiness checks passed'
  exit
fi
export ANDROID_SERIAL=emulator-5554
adb() { timeout --signal=TERM --kill-after=5 30 adb "$@"; }
package=atlow.chemi.mymada
out="$PWD/release-features"
mkdir -p "$out"
cleanup() {
  status=$?
  trap - EXIT
  set +e
  adb logcat -b all -d -v threadtime > "$out/logcat.txt"
  adb shell dumpsys notification --noredact > "$out/notifications.txt"
  adb shell dumpsys window > "$out/windows.txt"
  adb exec-out screencap -p > "$out/final-screen.png"
  adb shell cmd statusbar remove-tile "$package/.recieversAndServices.MyTileService"
  # Modern grants live in NotificationManager, not just the legacy secure setting.
  # Revoke and observe unbinding before force-stop/uninstall can trigger a rebind.
  if (( ${api:-0} >= 27 )); then
    for listener in NotificationService recieversAndServices.NotificationService; do
      adb shell cmd notification disallow_listener "$package/atlow.chemi.mymada.$listener" || status=1
      wait_dump "listener-stopped-$listener" '\(nothing\)' dumpsys activity services "$package/$package.$listener" || status=1
    done
  else
    adb shell settings delete secure enabled_notification_listeners
  fi
  adb shell am force-stop "$package"
  adb uninstall atlow.mymadaadmin
  adb shell rm -f /data/local/tmp/release-features.xml
  exit "$status"
}
trap cleanup EXIT
[[ $(adb shell id -u | tr -d '\r') == 0 ]]
adb shell 'iptables -w -C OUTPUT ! -o lo -j REJECT && ip6tables -w -C OUTPUT ! -o lo -j REJECT'
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
timeout 300 adb install --no-streaming release-fixtures/call-source.apk
if (( api >= 33 )); then
  adb shell pm grant atlow.mymadaadmin android.permission.POST_NOTIFICATIONS
  adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS
fi

# Poll observable readiness, never repeat a tap/broadcast or retry a failed test.
wait_dump() {
  name=$1; pattern=$2; shift 2
  deadline=$((SECONDS + 15))
  while :; do
    adb shell "$@" > "$out/$name.txt"
    if grep -E "$pattern" "$out/$name.txt"; then return; fi
    if (( SECONDS >= deadline )); then echo "Missing $name: $pattern" >&2; return 1; fi
    sleep .2
  done
}
wait_ui() {
  attribute=$1; text=$2
  deadline=$((SECONDS + 15))
  while :; do
    adb shell uiautomator dump /data/local/tmp/release-features.xml > /dev/null
    adb pull /data/local/tmp/release-features.xml "$out/ui.xml" > /dev/null
    if ruby .github/scripts/release-ui.rb --has "$out/ui.xml" "$attribute" "$text"; then return; fi
    if (( SECONDS >= deadline )); then echo "Missing UI $attribute=$text" >&2; return 1; fi
  done
}
tap_ui() {
  wait_ui "$1" "$2"
  read -r x y < <(ruby .github/scripts/release-ui.rb --tap "$out/ui.xml" "$1" "$2")
  adb shell input tap "$x" "$y"
}
launch() {
  adb shell am start -W -n "$package/.$1" > "$out/launch-$1.txt"
  grep -q '^Status: ok' "$out/launch-$1.txt"
}

# Reconfigure only the isolated fixture, preserving real application startup.
adb shell am force-stop "$package"
ruby .github/scripts/release-persistence.rb --fixture features > "$out/Settings.xml"
source .github/scripts/release-fixture-uid.sh
uid=$(release_fixture_uid "$package" "$out/fixture-identity")
label=$(adb shell ls -Zd "/data/user/0/$package" | awk '{print $1}')
[[ $uid =~ ^[0-9]+$ && $label == u:object_r:app_data_file:s0* ]]
adb push "$out/Settings.xml" "/data/user/0/$package/shared_prefs/Settings.xml"
adb shell mkdir -p "/data/user/0/$package/files/documents"
for pdf in 'bls[1].pdf' 'als[1].pdf' kuntres.pdf; do
  adb push "release-fixtures/documents/$pdf" "/data/user/0/$package/files/documents/$pdf"
done
adb shell "chown -R $uid:$uid /data/user/0/$package/shared_prefs /data/user/0/$package/files/documents"
adb shell "chcon -R $label /data/user/0/$package/shared_prefs /data/user/0/$package/files/documents"
[[ $(adb shell ls -Zd "/data/user/0/$package/shared_prefs/Settings.xml" | awk '{print $1}') == "$label" ]]
launch HomePage

# Actual OS-bound listeners receive real notifications from the offline fixture.
# Each installed native/RN component is exercised as the sole granted listener.
for listener in NotificationService recieversAndServices.NotificationService; do
  component="$package/atlow.chemi.mymada.$listener"
  if (( api >= 27 )); then
    adb shell cmd notification allow_listener "$component"
  else
    adb shell settings put secure enabled_notification_listeners "$component"
  fi
  wait_dump "listener-$listener" "ServiceRecord.*$listener" dumpsys activity services "$package"
  # Service creation precedes binding. First connection baselines old notifications,
  # so post only after NotificationManager exposes this exact listener's live binder.
  wait_dump "listener-connected-$listener" "$(listener_pattern "$component")" dumpsys notification --noredact
  id=$((4100 + ${#listener}))
  adb shell am broadcast --receiver-foreground --include-stopped-packages \
    -n atlow.mymadaadmin/.Source --ei id "$id" --es text "release-fixture-$id"
  wait_dump "call-$listener" "android.bigText.*release-fixture-$id" dumpsys notification --noredact
  wait_dump "overlay-$listener" 'ServiceRecord.*FloatingWidgetService' dumpsys activity services "$package"
  # API37 ActivityManagerShellCommand.runStopService returns -1 even for
  # result==1 ("Service stopped"). Require that message AND observed teardown.
  stop_status=0
  adb shell am stopservice -n "$package/.recieversAndServices.FloatingWidgetService" \
    > "$out/stop-overlay-$listener.txt" 2>&1 || stop_status=$?
  [[ $stop_status == 0 || $stop_status == 255 ]]
  grep -q '^Service stopped' "$out/stop-overlay-$listener.txt"
  wait_dump "overlay-stopped-$listener" '\(nothing\)' dumpsys activity services "$package/.recieversAndServices.FloatingWidgetService"
  # Grant the other identity before revoking this one so detection remains enabled.
  if [[ $listener == NotificationService ]]; then
    other="$package/atlow.chemi.mymada.recieversAndServices.NotificationService"
    if (( api >= 27 )); then
      adb shell cmd notification allow_listener "$other"
      adb shell cmd notification disallow_listener "$component"
    else
      adb shell settings put secure enabled_notification_listeners "$other"
    fi
  fi
done

# Installed popup and RN alias preserve their extras under obfuscation.
for activity in smsRes MadaCallActivity; do
  adb shell am start -W -n "$package/.$activity" --ei callT 1 --es text "release-popup-$activity" > "$out/popup-$activity.txt"
  wait_ui text "release-popup-$activity"
  cp "$out/ui.xml" "$out/popup-$activity-ui.xml"
  adb shell input keyevent KEYCODE_BACK
done
launch HomePage

# Exercise the installed legacy widget broadcast and actual SystemUI tile binder.
adb shell am broadcast --receiver-foreground -n "$package/.recieversAndServices.MetroWidget" -a ON_CLICK_TAG
wait_dump widget-start 'isForeground=true' dumpsys activity services "$package/.recieversAndServices.MetroService"
for phase in start playing; do
  adb shell pidof "$package" > "$out/widget-$phase-pid.txt"
  adb shell dumpsys media.audio_flinger > "$out/widget-$phase-flinger.txt"
  adb shell dumpsys audio > "$out/widget-$phase-audio.txt"
done
adb shell am broadcast --receiver-foreground -n "$package/.recieversAndServices.ActionReceiver" --es action stopM
wait_dump widget-stop '\(nothing\)' dumpsys activity services "$package/.recieversAndServices.MetroService"
adb shell dumpsys media.audio_flinger > "$out/widget-stop-flinger.txt"
adb shell dumpsys audio > "$out/widget-stop-audio.txt"
adb shell cmd statusbar add-tile "$package/.recieversAndServices.MyTileService"
adb shell cmd statusbar expand-settings
wait_dump tile-bound 'ServiceRecord.*MyTileService' dumpsys activity services "$package"
adb shell cmd statusbar click-tile "$package/.recieversAndServices.MyTileService"
wait_dump tile-start 'isForeground=true' dumpsys activity services "$package/.recieversAndServices.MetroService"
adb shell cmd statusbar click-tile "$package/.recieversAndServices.MyTileService"
wait_dump tile-stop '\(nothing\)' dumpsys activity services "$package/.recieversAndServices.MetroService"
adb shell cmd statusbar collapse

# Only document routes are enabled by the fixture: BLS is the initial destination.
launch UtillitiesAndTools
for route in 'BLS protocol' 'ALS protocol' '"Handling the deceased" pamphlet'; do
  if [[ $route != 'BLS protocol' ]]; then
    tap_ui content-desc 'open drawer'
    tap_ui text "$route"
  fi
  wait_ui text 'Saved copy'
  wait_ui content-desc 'Page 1 of '
  cp "$out/ui.xml" "$out/document-${route//[^a-zA-Z]/_}.xml"
  tap_ui content-desc 'Zoom in'
  wait_ui content-desc 'Page 1 of '
  adb exec-out screencap -p > "$out/document-${route//[^a-zA-Z]/_}.png"
done
adb logcat -b crash -d -v brief > "$out/crashes.txt"
if grep -F 'Process: atlow.chemi.mymada,' "$out/crashes.txt"; then exit 1; fi
bash .github/scripts/emulator-health.sh postflight "$out/health"
