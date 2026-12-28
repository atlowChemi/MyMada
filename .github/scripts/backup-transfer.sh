set -euo pipefail
pkg=atlow.chemi.mymada.debug
a() { adb -s emulator-5554 "$@"; }
b() { adb -s emulator-5556 "$@"; }
a shell bmgr list transports | grep -F '* com.android.localtransport/.LocalTransport'
b shell bmgr list transports | grep -F '* com.android.localtransport/.LocalTransport'
a shell bmgr enable true
b shell bmgr enable true
a shell settings put secure backup_local_transport_parameters fake_encryption_flag=true
a shell settings get secure backup_local_transport_parameters
a shell bmgr transport com.android.localtransport/.LocalTransport
a shell bmgr backupnow "$pkg"
a shell bmgr list sets
dir=$(a shell "find /cache /data -path '*/1/_full/$pkg' 2>/dev/null | head -1" | tr -d '\r')
if [[ -z $dir ]]; then
  a shell "find /cache /data -name _full -o -name '@pm@' 2>/dev/null" || true
  a logcat -d -s BackupManagerService LocalTransport | tail -40
  exit 1
fi
root=${dir%/1/_full/*}
[[ "$root" == /cache/* || "$root" == /data/* ]]
a shell "ls -l '$dir'"
a logcat -d -s BackupProbe | tee "$RUNNER_TEMP/probe.log"
grep -F 'flags=0x80000000 encrypted=false' "$RUNNER_TEMP/probe.log"
a exec-out "cat '$dir'" | tar tf - | tee "$RUNNER_TEMP/paths"
grep -F "/sp/Settings.xml" "$RUNNER_TEMP/paths"
if grep -E '/sp/(PhoneRecovery|PendingCommands).xml' "$RUNNER_TEMP/paths"; then exit 1; fi
a exec-out "cd '$root' && tar cf - 1" > "$RUNNER_TEMP/transport.tar"
b shell "cd '$root' && tar xf - && restorecon -RF 1" < "$RUNNER_TEMP/transport.tar"
b shell bmgr list sets
b shell bmgr restore 1 "$pkg"
