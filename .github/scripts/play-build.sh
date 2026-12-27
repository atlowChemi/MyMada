#!/usr/bin/env bash
set -euo pipefail
case "${PLAY_APP:?}" in
  mymada|admin) ;;
  *) echo 'Unknown Play app' >&2; exit 1 ;;
esac
if [[ ${REUSE_NATIVE:-} == true ]]; then
  test "$PLAY_APP" = admin
  exec bash packages/syncular-android/native/verify-release-symbols.sh "$RUNNER_TEMP/play-symbols" --reuse-native
fi
rustup toolchain install 1.98.0 --profile minimal --target aarch64-linux-android,armv7-linux-androideabi,i686-linux-android,x86_64-linux-android
export RUSTUP_TOOLCHAIN=1.98.0 CARGO_BUILD_JOBS=2
export SYNCULAR_SOURCE="$RUNNER_TEMP/syncular"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/30.0.16248370"
git init "$SYNCULAR_SOURCE"
git -C "$SYNCULAR_SOURCE" fetch --depth=1 https://github.com/syncular/syncular.git 60c0851d20fdd3b8342b859f3d9f9c0a6799d2f8
git -C "$SYNCULAR_SOURCE" checkout --detach FETCH_HEAD
bash packages/syncular-android/build-native.sh verify-release
