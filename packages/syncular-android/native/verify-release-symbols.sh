#!/usr/bin/env bash
# Never invoke upload tasks. Protected builds retain verified symbols only in runner temp.
set -euo pipefail
private=${1:?Expected an absolute private symbol directory}
cd "$(dirname "$0")/../../.."
gradle=(./gradlew --no-daemon --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g')
if [[ -n ${PLAY_APP:-} ]]; then gradle+=(--build-cache); fi
if [[ ${2:-} == --reuse-native ]]; then
  [[ $PLAY_APP == admin && $private == "$RUNNER_TEMP/play-symbols" ]]
else
  "${gradle[@]}" :syncular-android:bundleNativeLibraries -PsyncularNativeSource=local
fi
args=(-PsyncularNativeLock=build/native-bundle/native-bundle.properties
  -PsyncularNativeArchive=build/native-bundle/syncular-android-native.zip)
case "${PLAY_APP:-}" in
  admin)
    args+=("-PadminVersionCode=${RELEASE_VERSION_CODE:?}" "-PadminVersionName=${RELEASE_VERSION_NAME:?}"
      :admin:bundleRelease :admin:lintRelease) ;;
  mymada)
    args+=("-PreleaseVersionCode=${RELEASE_VERSION_CODE:?}" "-PreleaseVersionName=${RELEASE_VERSION_NAME:?}"
      "-PsyncularSymbolsDir=$private" :app:bundleRelease :app:testReleaseUnitTest :app:lintRelease
      -x :app:uploadCrashlyticsMappingFileRelease) ;;
  '')
    args+=("-PsyncularSymbolsDir=$private"
      :app:assembleDebug :app:assembleRelease :app:bundleRelease
      :app:testDebugUnitTest :app:testReleaseUnitTest
      :admin:assembleRelease :admin:bundleRelease -x :app:uploadCrashlyticsMappingFileRelease) ;;
  *) echo 'Unknown Play app' >&2; exit 1 ;;
esac
plan=$("${gradle[@]}" "${args[@]}" --dry-run)
if grep -Ei '^:.*:(upload|publish)' <<< "$plan"; then
  echo 'Unexpected upload or publication in the release verification graph' >&2
  exit 1
fi
"${gradle[@]}" "${args[@]}"
if [[ -n ${PLAY_APP:-} ]]; then
  dest="${RUNNER_TEMP:?}/play-symbols"
  if [[ $private == "$dest" ]]; then exit; fi
  mkdir -m 700 "$dest"
  cp -R "$private"/{arm64-v8a,armeabi-v7a,x86,x86_64,manifest.json} "$dest/"
  exit
fi
ruby packages/syncular-android/native/verify-packages.rb "$private" mymada \
  apps/mymada/build/outputs/apk/debug/app-debug.apk \
  apps/mymada/build/outputs/apk/release/app-release-unsigned.apk \
  apps/mymada/build/outputs/bundle/release/app-release.aab
ruby packages/syncular-android/native/verify-packages.rb "$private" admin \
  apps/admin/build/outputs/apk/release/admin-release-unsigned.apk \
  apps/admin/build/outputs/bundle/release/admin-release.aab
