#!/usr/bin/env bash
set -euo pipefail
adb() { timeout --signal=TERM --kill-after=5 120 adb "$@"; }
cleanup() {
  status=$?
  trap - EXIT
  if (( status != 0 )); then
    adb logcat -b all -d -v threadtime > profile-apks/failure-logcat.txt || true
    adb shell dumpsys activity > profile-apks/failure-activity.txt || true
    adb shell ps -A > profile-apks/failure-processes.txt || true
  fi
  exit "$status"
}
trap cleanup EXIT
adb shell getprop ro.build.fingerprint > profile-apks/device.txt
lscpu > profile-apks/host.txt
round=0
for profile in production s z z s production; do
  round=$((round + 1))
  echo "Round $round: $profile install"
  adb install --no-streaming -r "profile-apks/$profile.apk"
  echo "Round $round: $profile force-stop"
  adb shell am force-stop dev.mymada.syncular.test
  echo "Round $round: $profile binding checks"
  adb shell am instrument -w -e class dev.mymada.syncular.SyncularClientTest \
    dev.mymada.syncular.test/androidx.test.runner.AndroidJUnitRunner > "profile-apks/$round-$profile-checks.txt"
  grep -Eq '^OK \(4 tests\)' "profile-apks/$round-$profile-checks.txt"
  echo "Round $round: $profile workload"
  adb shell am instrument -w -e class dev.mymada.syncular.SyncularWorkloadTest -e nativeBenchmark true \
    dev.mymada.syncular.test/androidx.test.runner.AndroidJUnitRunner > "profile-apks/$round-$profile-workload.txt"
  grep -Eq '^OK \(1 test\)' "profile-apks/$round-$profile-workload.txt"
done
