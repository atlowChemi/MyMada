#!/usr/bin/env bash
# Use the Gradle plugin's pinned CLI on the signed build's original inputs.
set -euo pipefail
umask 077
tmp=${RUNNER_TEMP:?}
app=atlow.chemi.mymada
google=$(jq -er --arg app "$app" '.client[] | select(.client_info.android_client_info.package_name == $app) | .client_info.mobilesdk_app_id' apps/mymada/google-services.json)
[[ $google =~ ^1:[0-9]+:android:[0-9a-f]+$ ]]
echo "fc12e6a06876fac848741cc1f70b2b65725471da039357a7d30df607f9e26569  $tmp/buildtools.jar" | sha256sum -c -
cli=(java -jar "$tmp/buildtools.jar" -googleAppId "$google" -androidApplicationId "$app")
symbols=(-symbolGenerator breakpad -symbolFileCacheDir "$tmp/breakpad")
case "$1" in
  prepare)
    id=$(sed -n 's/.*mapping_file_id.*>\([0-9a-f]\{32\}\)<\/string>.*/\1/p' "$tmp/mapping.xml")
    [[ $id =~ ^[0-9a-f]{32}$ ]]
    unzip -p "$RELEASE_BUNDLE" base/resources.pb > "$tmp/resources.pb"
    grep -aFq "$id" "$tmp/resources.pb"
    grep -aFq "$google" "$tmp/resources.pb"
    unzip -p "$RELEASE_BUNDLE" BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map > "$tmp/mapping.txt"
    test -s "$tmp/mapping.txt"
    cmp "$tmp/mapping.txt" apps/mymada/build/outputs/mapping/release/mapping.txt
    "${cli[@]}" -generateNativeSymbols -unstrippedLibrariesDir "$tmp/play-symbols" "${symbols[@]}"
    files=("$tmp"/breakpad/*.sym)
    test "${#files[@]}" = 8
    jq -r '.[].id' "$tmp/play-symbols/manifest.json" | sort > "$tmp/expected-ids"
    awk '/^INFO CODE_ID / {print tolower($3)}' "${files[@]}" | sort | diff - "$tmp/expected-ids"
    ;;
  crashlytics-native)
    "${cli[@]}" -uploadNativeSymbols "${symbols[@]}"
    # Buildtools removes each successfully uploaded file.
    test -z "$(ls -A "$tmp/breakpad")"
    ;;
  crashlytics-mapping)
    "${cli[@]}" -uploadMappingFile "$tmp/mapping.txt" -resourceFile "$tmp/mapping.xml" -obfuscatorName R8
    ;;
  *) exit 1 ;;
esac
