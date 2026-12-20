#!/usr/bin/env bash
set -euo pipefail
: "${SYNCULAR_SOURCE:?Set to a clean Syncular checkout}"
revision=60c0851d20fdd3b8342b859f3d9f9c0a6799d2f8
test "$(git -C "$SYNCULAR_SOURCE" rev-parse HEAD)" = "$revision"
git -C "$SYNCULAR_SOURCE" diff --quiet HEAD
test "$(rustc --version | cut -d ' ' -f 2)" = 1.98.0
root=$(cd "$(dirname "$0")" && pwd)
# Build the pin plus the reviewed patch from an export, leaving the checkout clean.
# The ceiling keeps git from resolving patch paths against this repository.
source="$root/build/syncular"
rm -rf "$source"
mkdir -p "$source"
git -C "$SYNCULAR_SOURCE" archive "$revision" rust LICENSE | tar -x -C "$source"
GIT_CEILING_DIRECTORIES="$root/build" git -C "$source" apply "$root/native/syncular-ffi-split-round.patch"
export CARGO_TARGET_DIR="$root/build/rust"
if [[ "${1:-}" = test ]]; then
  # Host regressions of the patched core through its C ABI; loopback and local files only.
  mkdir "$source/rust/crates/ffi/tests"
  cp "$root/native/split_round.rs" "$source/rust/crates/ffi/tests/"
  for action in test build; do
    cargo "$action" --manifest-path "$source/rust/Cargo.toml" --locked -p syncular-ffi --features native-transport
  done
  library="$CARGO_TARGET_DIR/debug/libsyncular.$([[ "$(uname -s)" = Darwin ]] && echo dylib || echo so)"
  ruby "$root/test-chat-subscriptions.rb" "$library"
  ruby "$root/test-chat-subscriptions.rb" "$library" dictionary
  exit
fi
: "${ANDROID_NDK_HOME:?Set to Android NDK 30.0.16248370}"
grep -q 'Pkg.Revision = 30.0.16248370' "$ANDROID_NDK_HOME/source.properties"
case "$(uname -s)" in
  Darwin) host=darwin-x86_64 ;;
  Linux) host=linux-x86_64 ;;
  *) echo 'Use macOS or Linux with NDK r30' >&2; exit 1 ;;
esac
tools="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host/bin"
mkdir -p "$root/build/licenses"
cp "$source/LICENSE" "$root/build/licenses/syncular-Apache-2.0.txt"
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  case "$abi" in
    arm64-v8a) target=aarch64-linux-android; clang=aarch64-linux-android ;;
    armeabi-v7a) target=armv7-linux-androideabi; clang=armv7a-linux-androideabi ;;
    x86) target=i686-linux-android; clang=i686-linux-android ;;
    x86_64) target=x86_64-linux-android; clang=x86_64-linux-android ;;
  esac
  key=${target//-/_}
  linker=$(printf '%s' "$key" | tr '[:lower:]' '[:upper:]')
  env "CC_$key=$tools/${clang}24-clang" "AR_$key=$tools/llvm-ar" \
    "CARGO_TARGET_${linker}_LINKER=$tools/${clang}24-clang" \
    cargo build --manifest-path "$source/rust/Cargo.toml" --locked --release \
      --target "$target" -p syncular-ffi --features native-transport
  out="$root/build/native/$abi"
  mkdir -p "$out"
  cp "$CARGO_TARGET_DIR/$target/release/libsyncular.so" "$out/"
  "$tools/${clang}24-clang" -shared -fPIC -O2 -Wall -Wextra -Werror -Wno-unused-parameter \
    -Wl,-z,max-page-size=16384 -I"$source/rust" "$root/bridge.c" \
    -L"$out" -lsyncular -o "$out/libsyncular_jni.so"
  "$tools/llvm-strip" --strip-unneeded "$out/"*.so
  if [[ "$abi" = arm64-v8a || "$abi" = x86_64 ]]; then
    for library in "$out/"*.so; do
      "$tools/llvm-readelf" -lW "$library" |
        awk '$1 == "LOAD" { seen = 1; if ($NF != "0x4000") exit 1 } END { if (!seen) exit 1 }'
    done
  fi
done
