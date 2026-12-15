#!/usr/bin/env bash
set -euo pipefail
mode=${1:?Expected pack or restore}
archive=${2:?Expected archive path}
home=${GRADLE_USER_HOME:-$HOME/.gradle}
case "$mode" in
  pack)
    # Dependency artifacts/metadata and the wrapper only: no credentials, daemon
    # state, init scripts or machine-specific transforms.
    tar -czf "$archive" --exclude='*.lock' --exclude='gc.properties' \
      -C "$home" caches/modules-2 wrapper/dists
    ;;
  restore)
    # Replace stale dependency metadata restored by setup-gradle.
    mkdir -p "$home/caches" "$home/wrapper"
    rm -rf "$home/caches/modules-2" "$home/wrapper/dists"
    tar -xzf "$archive" -C "$home"
    ;;
  *) echo "Unknown snapshot operation: $mode" >&2; exit 1 ;;
esac
