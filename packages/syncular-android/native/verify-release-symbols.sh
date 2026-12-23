#!/usr/bin/env bash
# Same-job rehearsal only. Never export private libraries or invoke upload tasks.
set -euo pipefail
private=${1:?Expected an absolute private symbol directory}
cd "$(dirname "$0")/../../.."
gradle=(./gradlew --no-daemon --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g')
"${gradle[@]}" :syncular-android:bundleNativeLibraries -PsyncularNativeSource=local
args=("-PsyncularSymbolsDir=$private"
  -PsyncularNativeLock=build/native-bundle/native-bundle.properties
  -PsyncularNativeArchive=build/native-bundle/syncular-android-native.zip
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
