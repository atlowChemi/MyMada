#!/usr/bin/env bash
set -euo pipefail
out="$PWD/release-baseline"
tool="$RUNNER_TEMP/bundletool-1.18.3.jar"
key="$RUNNER_TEMP/baseline-only.p12"
trap 'rm -f "$key" "$tool" "$RUNNER_TEMP/baseline.apks"; rm -rf "$RUNNER_TEMP"/baseline-api24-armv7 "$RUNNER_TEMP"/baseline-api37-arm64 "$RUNNER_TEMP"/baseline-api37-x86_64' EXIT
mkdir -p "$out"
{
  git rev-parse HEAD
  git rev-parse HEAD:apps/mymada
  git status --porcelain
  java -version 2>&1
  ./gradlew --version
  cat gradle/wrapper/gradle-wrapper.properties gradle.properties
} > "$out/toolchain.txt"
cp apps/mymada/proguard-rules.pro "$out/app-proguard-rules.pro"
# Keep the release configuration intact. Only the external mapping upload is excluded.
args=(:app:assembleRelease :app:bundleRelease :app:testReleaseUnitTest :app:lintRelease
  -x :app:uploadCrashlyticsMappingFileRelease
  --no-daemon --build-cache '-Dorg.gradle.jvmargs=-Xmx3g')
printf '%q ' ./gradlew "${args[@]}" > "$out/build-command.txt"
./gradlew "${args[@]}" 2>&1 | tee "$out/build.log"
./gradlew :app:dependencies --configuration releaseRuntimeClasspath --no-daemon \
  > "$out/release-runtime-dependencies.txt"
cp apps/mymada/build/outputs/apk/release/app-release-unsigned.apk "$out/"
cp apps/mymada/build/outputs/bundle/release/app-release.aab "$out/"
cp -R apps/mymada/build/outputs/mapping/release "$out/r8"
# A widget broadcast alone bypasses Glance rendering. Check the constructor
# WorkManager invokes reflectively in the optimized APK.
"$ANDROID_HOME/build-tools/37.0.0/dexdump" "$out/app-release-unsigned.apk" | awk '
  /Class descriptor/ { merger = /Landroidx\/work\/OverwritingInputMerger;/ }
  merger && $1 == "name" { ctor = /<init>/ }
  merger && $1 == "type" { ctor = ctor && /\(\)V/ }
  merger && ctor && $1 == "access" && /PUBLIC/ { found = 1 }
  END { if (!found) { print "Missing public OverwritingInputMerger()" > "/dev/stderr"; exit 1 } }
'
ruby .github/scripts/release-size.rb "$out/app-release-unsigned.apk" "$out/app-release.aab" > "$out/size.json"
apkanalyzer dex packages --defined-only "$out/app-release-unsigned.apk" > "$out/dex-packages.txt"
apkanalyzer dex packages --defined-only --proguard-mappings "$out/r8/mapping.txt" \
  "$out/app-release-unsigned.apk" > "$out/dex-packages-original-names.txt"
apkanalyzer dex references "$out/app-release-unsigned.apk" > "$out/dex-references.txt"

curl --fail --location --retry 3 -o "$tool" \
  https://github.com/google/bundletool/releases/download/1.18.3/bundletool-all-1.18.3.jar
echo "a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29  $tool" | sha256sum -c -
java -jar "$tool" version > "$out/bundletool-version.txt"
# A disposable key enables comparable split packaging; it is not a release identity.
keytool -genkeypair -keystore "$key" -storepass baseline-only -keypass baseline-only \
  -alias baseline -keyalg RSA -keysize 2048 -validity 30 -dname 'CN=CI size measurement only'
java -jar "$tool" build-apks --bundle="$out/app-release.aab" --output="$RUNNER_TEMP/baseline.apks" \
  --ks="$key" --ks-key-alias=baseline --ks-pass=pass:baseline-only --key-pass=pass:baseline-only
mkdir -p "$out/devices"
for config in api24-armv7 api37-arm64 api37-x86_64; do
  case "$config" in
    api24-armv7) abi=armeabi-v7a; api=24; density=320; locale=en ;;
    api37-arm64) abi=arm64-v8a; api=37; density=420; locale=he ;;
    api37-x86_64) abi=x86_64; api=37; density=320; locale=en ;;
  esac
  spec="$out/devices/$config.json"
  printf '{"supportedAbis":["%s"],"supportedLocales":["%s"],"screenDensity":%s,"sdkVersion":%s}\n' \
    "$abi" "$locale" "$density" "$api" > "$spec"
  java -jar "$tool" get-size total --apks="$RUNNER_TEMP/baseline.apks" --device-spec="$spec" \
    > "$out/devices/$config-download.csv"
  splits="$RUNNER_TEMP/baseline-$config"
  java -jar "$tool" extract-apks --apks="$RUNNER_TEMP/baseline.apks" --device-spec="$spec" --output-dir="$splits"
  ruby .github/scripts/release-size.rb "$splits"/*.apk > "$out/devices/$config-splits.json"
done
cat > "$out/README.txt" <<'NOTES'
Unsigned optimized APK and AAB; no production signing or publishing.
Current keep rules and resource-shrinking configuration are unchanged.
Crashlytics mapping upload alone is excluded; resolved R8 configuration is in r8/.
APK/AAB compressed contributions and ZIP overhead are in size.json.
DEX package-tree sizes are cumulative: do not sum parent and child rows.
bundletool download CSVs estimate compressed delivery for the recorded device specs.
Sum split JSON bytes for package-file storage; unpacked payload is reported separately.
These are not total installed app storage: ART, extracted files, cache and user data vary.
The split APKs use a disposable measurement key and are not comparable signing/upgrade evidence.
No startup/performance claim is made by this artifact-size report.
NOTES
if [[ -n ${GITHUB_STEP_SUMMARY:-} ]]; then
  {
    echo '## Optimized release baseline'
    echo 'No shrinking rules changed. Unsigned artifacts; disposable signing for split-size estimates.'
    echo '```json'
    cat "$out/size.json"
    echo '```'
    echo 'See release-baseline artifact for dependency tree, R8 outputs, device specs and split download/storage estimates.'
    echo 'Runtime startup/navigation sampling is a separate measurement; source reduction is not a speed claim.'
  } >> "$GITHUB_STEP_SUMMARY"
fi
