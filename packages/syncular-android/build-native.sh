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
umask 077
private=$(mktemp -d "$root/build/private-symbols.XXXXXXXX")
# Do not leave debug objects in a reusable Cargo target or expose unverified
# libraries to Gradle. Hosted candidates are disposable, never symbol stores.
export CARGO_TARGET_DIR="$private/target"
cleanup() {
  rm -rf "$CARGO_TARGET_DIR" "$private/deploy"
  if [[ ${CI:-} == true || ! -f "$private/manifest.json" ]]; then rm -rf "$private"; fi
}
trap cleanup EXIT
export CARGO_PROFILE_RELEASE_DEBUG=line-tables-only CARGO_PROFILE_RELEASE_STRIP=none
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
    cargo rustc --manifest-path "$source/rust/Cargo.toml" --locked --release --lib \
      --target "$target" -p syncular-ffi --features native-transport -- -C link-arg=-Wl,--build-id=sha1
  out="$private/$abi"
  mkdir -p "$out" "$private/deploy/$abi"
  cp "$CARGO_TARGET_DIR/$target/release/libsyncular.so" "$out/"
  "$tools/${clang}24-clang" -shared -fPIC -O2 -gline-tables-only -Wl,--build-id=sha1 \
    -Wall -Wextra -Werror -Wno-unused-parameter \
    -Wl,-z,max-page-size=16384 -I"$source/rust" "$root/bridge.c" \
    -L"$out" -lsyncular -o "$out/libsyncular_jni.so"
  for library in "$out/"*.so; do
    "$tools/llvm-strip" --strip-unneeded -o "$private/deploy/$abi/${library##*/}" "$library"
  done
  if [[ "$abi" = arm64-v8a || "$abi" = x86_64 ]]; then
    for library in "$private/deploy/$abi/"*.so; do
      "$tools/llvm-readelf" -lW "$library" |
        awk '$1 == "LOAD" { seen = 1; if ($NF != "0x4000") exit 1 } END { if (!seen) exit 1 }'
    done
  fi
done
PATH="$tools:$PATH" ruby "$root/native/verify-symbols.rb" "$private" "$private/deploy" --record
rm -rf "$root/build/native"
mv "$private/deploy" "$root/build/native"
# Gradle sees only checksums of public inputs and verified stripped outputs.
(cd "$root" && shasum -a 256 bridge.c build-native.sh native/syncular-ffi-split-round.patch build/native/*/*.so) \
  > "$root/build/verified-native.sha256"
if [[ ${1:-} == verify-release ]]; then
  rm -rf "$CARGO_TARGET_DIR"
  PATH="$tools:$PATH" bash "$root/native/verify-release-symbols.sh" "$private"
fi
if [[ ${CI:-} != true ]]; then echo "Private same-link symbols: $private"; fi
