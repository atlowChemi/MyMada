#!/usr/bin/env bash
set -euo pipefail
case "$1" in
  mymada) expected=4C:23:09:A5:E2:48:74:48:6F:D8:B4:B0:C5:15:8F:CF:28:C6:82:C4:46:49:6A:8A:F2:F9:E4:AD:E1:73:0F:3D ;;
  admin) expected=18:22:B1:DE:0C:89:52:A8:21:87:86:6A:64:4B:9F:58:3C:17:3F:BF:42:54:E8:7E:09:1F:24:B5:18:55:06:4B ;;
  *) exit 1 ;;
esac
actual=$(keytool -J-Duser.language=en -printcert -jarfile "$2" | awk '$1 == "SHA256:" {print $2}')
if [[ $actual != "$expected" ]]; then
  echo "Unexpected $1 upload certificate: $actual" >&2
  exit 1
fi
echo "Verified $1 upload certificate: $actual"
