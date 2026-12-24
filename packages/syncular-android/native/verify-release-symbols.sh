#!/usr/bin/env bash
# Never invoke upload tasks. Protected Admin builds retain verified symbols only in runner temp.
set -euo pipefail
private=${1:?Expected an absolute private symbol directory}
cd "$(dirname "$0")/../../.."
gradle=(./gradlew --no-daemon --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g')
"${gradle[@]}" :syncular-android:bundleNativeLibraries -PsyncularNativeSource=local
args=(-PsyncularNativeLock=build/native-bundle/native-bundle.properties
  -PsyncularNativeArchive=build/native-bundle/syncular-android-native.zip)
if [[ ${ADMIN_PLAY_BUILD:-} == true ]]; then
  "${gradle[@]}" "${args[@]}" :admin:bundleRelease :admin:lintRelease
  dest="${RUNNER_TEMP:?}/admin-symbols"
  mkdir -m 700 "$dest"
  cp -R "$private"/{arm64-v8a,armeabi-v7a,x86,x86_64,manifest.json} "$dest/"
  exit
fi
args+=("-PsyncularSymbolsDir=$private"
  :app:assembleDebug :app:assembleRelease :app:bundleRelease
  :app:testDebugUnitTest :app:testReleaseUnitTest
  :admin:assembleRelease :admin:bundleRelease -x :app:uploadCrashlyticsMappingFileRelease)
plan=$("${gradle[@]}" "${args[@]}" --dry-run)
if grep -Ei '^:.*:(upload|publish)' <<< "$plan"; then
  echo 'Unexpected upload or publication in the release verification graph' >&2
  exit 1
fi
"${gradle[@]}" "${args[@]}"
ruby packages/syncular-android/native/verify-packages.rb "$private" \
  apps/mymada/build/outputs/apk/debug/app-debug.apk \
  apps/mymada/build/outputs/apk/release/app-release-unsigned.apk \
  apps/mymada/build/outputs/bundle/release/app-release.aab \
  apps/admin/build/outputs/apk/release/admin-release-unsigned.apk \
  apps/admin/build/outputs/bundle/release/admin-release.aab
