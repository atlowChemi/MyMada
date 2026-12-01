#!/usr/bin/env bash

# Sourced by release checks; use their bounded adb function.
release_fixture_uid() {
  local package=$1 evidence=$2 expected actual
  adb shell dumpsys package "$package" > "$evidence-package.txt" || return
  adb shell ls -lndZ "/data/user/0/$package" > "$evidence-data.txt" || return
  expected=$(awk '/^[[:space:]]*userId=[0-9]+/ {sub(/.*userId=/, ""); print $1; exit}' "$evidence-package.txt")
  actual=$(adb shell stat -c %u "/data/user/0/$package" | tr -d '\r') || return
  if [[ ! $expected =~ ^[0-9]+$ || ! $actual =~ ^[0-9]+$ || $expected != "$actual" ]]; then
    echo "Invalid release fixture: $package PackageManager UID=$expected, data-directory UID=$actual" >&2
    return 1
  fi
  echo "$expected"
}

if [[ ${1:-} == --self-test ]]; then
  set -euo pipefail
  scratch=$(mktemp -d)
  trap 'rm -rf "$scratch"' EXIT
  mock_expected=10087 mock_actual=10087
  adb() {
    case "$*" in
      'shell dumpsys package fixture') printf '  userId=%s\n' "$mock_expected" ;;
      'shell ls -lndZ /data/user/0/fixture') echo 'fixture metadata' ;;
      'shell stat -c %u /data/user/0/fixture') printf '%s\r\n' "$mock_actual" ;;
      *) return 1 ;;
    esac
  }
  [[ $(release_fixture_uid fixture "$scratch/check") == 10087 ]]
  mock_actual=10086
  if release_fixture_uid fixture "$scratch/check" 2>"$scratch/error"; then exit 1; fi
  grep -q 'PackageManager UID=10087, data-directory UID=10086' "$scratch/error"
  mock_expected=''
  if release_fixture_uid fixture "$scratch/check" 2>"$scratch/error"; then exit 1; fi
  mock_expected=10087 mock_actual=''
  if release_fixture_uid fixture "$scratch/check" 2>"$scratch/error"; then exit 1; fi
  echo 'Release fixture UID checks passed'
fi
