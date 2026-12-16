#!/usr/bin/env bash
set -euo pipefail
adb shell getprop ro.build.fingerprint > profile-apks/device.txt
lscpu > profile-apks/host.txt
round=0
for profile in production s z z s production; do
  round=$((round + 1))
  adb install -r "profile-apks/$profile.apk"
  adb shell am force-stop dev.mymada.syncular.test
  adb shell am instrument -w -e class dev.mymada.syncular.SyncularClientTest \
    dev.mymada.syncular.test/androidx.test.runner.AndroidJUnitRunner > "profile-apks/$round-$profile-checks.txt"
  grep -Eq '^OK \(4 tests\)' "profile-apks/$round-$profile-checks.txt"
  adb shell am instrument -w -e class dev.mymada.syncular.SyncularWorkloadTest -e nativeBenchmark true \
    dev.mymada.syncular.test/androidx.test.runner.AndroidJUnitRunner > "profile-apks/$round-$profile-workload.txt"
  grep -Eq '^OK \(1 test\)' "profile-apks/$round-$profile-workload.txt"
done
