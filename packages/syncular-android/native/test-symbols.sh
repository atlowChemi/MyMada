#!/usr/bin/env bash
# Offline Android ELF fixtures; requires the four Rust targets and LLVM on PATH.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
mkdir -p "$root/build"
tmp=$(mktemp -d "$root/build/symbol-test.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
cat > lib.rs <<'EOF'
#![no_std]
#[no_mangle]
pub extern "C" fn syncular_client_new(x: i32) -> i32 { x + 1 }
EOF
echo 'int Java_dev_mymada_syncular_Native_open(int x) { return x + 1; }' > bridge.c
while read -r abi target; do
  mkdir -p "private/$abi" "deploy/$abi"
  rustc --target "$target" --crate-type lib --emit=obj -O -C debuginfo=line-tables-only lib.rs
  flags=(--target="${target}24" -fuse-ld=lld -nostdlib -shared '-Wl,--build-id=sha1')
  clang "${flags[@]}" lib.o -o "private/$abi/libsyncular.so"
  clang "${flags[@]}" -O2 -gline-tables-only bridge.c -o "private/$abi/libsyncular_jni.so"
  for file in private/"$abi"/*.so; do
    llvm-strip --strip-unneeded -o "deploy/$abi/${file##*/}" "$file"
  done
done <<'EOF'
arm64-v8a aarch64-linux-android
armeabi-v7a armv7-linux-androideabi
x86 i686-linux-android
x86_64 x86_64-linux-android
EOF
verify() { ruby "$root/native/verify-symbols.rb" private deploy "$@"; }
reject() {
  if verify >log 2>&1; then echo "Accepted $1" >&2; exit 1; fi
  grep -F "$1" log
}
verify --record
verify
# AAB layout fixtures: only MyMada ships the Crashlytics NDK runtime.
mkdir base
cp -R deploy base/lib
zip -q -r admin.aab base
for abi in base/lib/*; do
  touch "$abi"/libcrashlytics{,-common,-handler,-trampoline}.so
done
zip -q -r mymada.aab base
package() { ruby "$root/native/verify-packages.rb" private "$@"; }
package admin admin.aab
package mymada mymada.aab
if package mymada admin.aab || package admin mymada.aab; then
  echo 'Accepted the wrong app runtime' >&2; exit 1
fi
printf x >> base/lib/x86/libsyncular.so
zip -q mymada.aab base/lib/x86/libsyncular.so
if package mymada mymada.aab; then echo 'Accepted changed AAB library' >&2; exit 1; fi

full=private/arm64-v8a/libsyncular.so
cp "$full" original
llvm-objcopy --remove-section=.debug_line original "$full"
reject 'Missing symbols'
cp original "$full"
printf x >> "$full"
reject 'manifest mismatch'
mv original "$full"
file=deploy/arm64-v8a/libsyncular.so
mv "$file" saved
reject 'Unexpected ABI'
cp private/arm64-v8a/libsyncular.so "$file"
reject 'Unstripped'
cp deploy/x86/libsyncular.so "$file"
reject 'Wrong machine'
cp deploy/arm64-v8a/libsyncular_jni.so "$file"
reject 'Build ID mismatch'
llvm-objcopy --remove-section=.note.gnu.build-id saved "$file"
reject 'Missing or ambiguous ID'
cp saved "$file"
printf x >> "$file"
reject 'manifest mismatch'
