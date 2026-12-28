set -euo pipefail
[[ "$RUNNER_ENVIRONMENT" == github-hosted ]]
image='system-images;android-34;google_apis;x86_64'
sdkmanager "$image" emulator platform-tools
sudo chmod 666 /dev/kvm
mkdir -p "$ANDROID_AVD_HOME"
for avd in test second; do
  echo no | "$ANDROID_HOME/cmdline-tools/16111833/bin/avdmanager" create avd -n "$avd" -k "$image" -d pixel_2
done
bash .github/scripts/emulator-smoke.sh isolate
adb start-server
port=5554
for avd in test second; do
  "$ANDROID_HOME/emulator/emulator" -avd "$avd" -port "$port" -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader -memory 2048 -cores 2 -no-metrics >"$RUNNER_TEMP/$avd.log" 2>&1 &
  export ANDROID_SERIAL=emulator-$port
  timeout 180 adb wait-for-device || { tail -40 "$RUNNER_TEMP/$avd.log"; exit 1; }
  adb root || true
  timeout 180 bash -c 'until [[ $(adb shell getprop sys.boot_completed | tr -d "\r") == 1 ]]; do sleep 2; done'
  [[ $(adb shell id -u) == 0 ]]
  adb shell 'iptables -w -I OUTPUT ! -o lo -j REJECT && ip6tables -w -I OUTPUT ! -o lo -j REJECT'
  adb shell 'iptables -w -C OUTPUT ! -o lo -j REJECT && ip6tables -w -C OUTPUT ! -o lo -j REJECT'
  adb shell bmgr enable true
  timeout 90 bash -c 'until adb shell bmgr list transports | grep -q com.android.localtransport; do sleep 2; done' || { adb shell dumpsys backup | head -50; exit 1; }
  adb shell bmgr list transports
  adb shell bmgr transport com.android.localtransport/.LocalTransport
  adb shell settings put secure backup_local_transport_parameters fake_encryption_flag=true,is_device_transfer=true
  adb shell settings get secure backup_local_transport_parameters
  adb shell 'pm path com.android.localtransport'
  adb pull /system/priv-app/LocalTransport/LocalTransport.apk "$RUNNER_TEMP/transport.apk"
  unzip -p "$RUNNER_TEMP/transport.apk" classes.dex | strings | grep -Ei 'flag|encrypt|parameters|device_transfer' || true
  adb install -t apps/mymada/build/outputs/apk/debug/app-debug.apk
  adb install -t apps/mymada/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
  echo "$avd ready, guest IPv4/IPv6 isolated"
  port=5556
done
unset ANDROID_SERIAL
cd services/backend
NATIVE_SYNC_SERIAL=emulator-5554 node --import reylo/register --test test/sync.test.ts
