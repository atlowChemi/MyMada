#!/usr/bin/env bash
# Offline, with disposable artifacts and a local replacement for gh.
set -euo pipefail
# GitHub resolves omitted environment secrets to empty strings in reusable jobs.
ruby -ryaml <<'RUBY'
caller = YAML.safe_load(File.read('.github/workflows/android-auto.yml'), aliases: true)
publisher = YAML.safe_load(File.read('.github/workflows/android-publish.yml'), aliases: true)
forwarded = caller.fetch('jobs').fetch('publish').fetch('secrets')
jobs = publisher.fetch('jobs')
levels = %w[none read write]
caller.fetch('jobs').each do |name, job|
  next unless job['uses'] == './.github/workflows/android-publish.yml'
  jobs.each do |nested, definition|
    definition.fetch('permissions', publisher.fetch('permissions')).each do |scope, required|
      allowed = job.fetch('permissions').fetch(scope, 'none')
      abort "#{name}/#{nested} needs #{scope}: #{required}, allowed #{allowed}" if levels.index(required) > levels.index(allowed)
    end
  end
end
abort 'Unconfirmed Play submissions must not create tags' unless
  jobs.dig('release', 'outputs', 'tag').include?("steps.submit.outputs.published == 'true' && steps.tag.outputs.tag") &&
  jobs.dig('tag', 'if') == "needs.release.outputs.tag != ''" &&
  jobs.dig('prerelease', 'if').include?("needs.tag.result == 'success'")
declared = publisher.fetch(true).fetch('workflow_call').fetch('secrets') # YAML 1.1 parses on as true
names = %w[ANDROID_UPLOAD_KEYSTORE_BASE64 ANDROID_UPLOAD_KEYSTORE_PASSWORD
           ADMIN_UPLOAD_KEYSTORE_BASE64 ADMIN_UPLOAD_KEYSTORE_PASSWORD BETA_RETRY_KEY]
abort 'Unexpected publisher secrets' unless forwarded.keys.sort == names.sort
names.each do |name|
  abort "Missing publisher input: #{name}" unless declared.key?(name) &&
    forwarded.fetch(name) == "${{ secrets.#{name} }}"
end
abort 'Promotion must not receive signing keys' if caller.fetch('jobs').fetch('open-testing').key?('secrets')
abort 'Open testing must use the testing identity' unless jobs.dig('open-testing', 'environment') == 'production'
RUBY
script="$PWD/.github/scripts/play-beta-candidate.sh"
build="$PWD/.github/scripts/play-build.sh"
verify="$PWD/packages/syncular-android/native/verify-release-symbols.sh"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
export GITHUB_RUN_ID=42 GITHUB_REPOSITORY=test/app GITHUB_SHA=abc RELEASE_VERSION_CODE=12833
export RELEASE_BUNDLE=apps/mymada/build/outputs/bundle/release/app-release.aab
export GRADLE_USER_HOME="$PWD/gradle" RUNNER_TEMP="$PWD/first"
export BETA_RETRY_KEY
BETA_RETRY_KEY=$(openssl rand -hex 32)
jar="$GRADLE_USER_HOME/caches/modules-2/files-2.1/com.google.firebase/firebase-crashlytics-buildtools/3.0.8/fixture"
xml=apps/mymada/build/generated/res/injectCrashlyticsMappingFileIdRelease/values
mkdir -p "${RELEASE_BUNDLE%/*}" "$jar" "$xml" first/play-symbols
echo bundle > "$RELEASE_BUNDLE"
echo abc > "${RELEASE_BUNDLE%/*}/source-commit.txt"
echo private > first/play-symbols/manifest.json
touch "$jar/tools.jar" "$xml/com_google_firebase_crashlytics_mappingfileid.xml"
bash "$script" seal
mv apps/mymada/build/outputs saved
cat > gh <<'EOF'
#!/usr/bin/env bash
set -eu
if [[ $1 == api ]]; then
  echo beta-receipts-1
elif [[ $5 == syncular-* ]]; then
  cp first/syncular.gpg "$7/"
elif [[ $5 == beta-receipts-1 ]]; then
  mkdir "$7"
  echo '{}' > "$7/beta-receipts.jsonl"
else
  test "$5" = play-publish-beta-12833-abc-42
  cp -R saved "$7"
fi
EOF
chmod +x gh
export PATH="$PWD:$PATH" RUNNER_TEMP="$PWD/retry"
mkdir retry
bash "$script" restore
diff -r first/play-symbols retry/play-symbols
grep -qx '{}' retry/beta-receipts.jsonl

# Only the native archive, pin and companions cross the app boundary.
native=packages/syncular-android/build/native-bundle
mkdir -p "$native" admin packages/syncular-android/native
echo archive > "$native/syncular-android-native.zip"
echo pin > "$native/native-bundle.properties"
RUNNER_TEMP="$PWD/first" bash "$script" seal-native
mv "$native" original
export RUNNER_TEMP="$PWD/admin"
bash "$script" restore-native
diff -r original "$native"
diff -r first/play-symbols admin/play-symbols
test "$(ls admin)" = play-symbols
cp "$verify" packages/syncular-android/native/
cat > gradlew <<'EOF'
#!/usr/bin/env bash
[[ $* == *:admin:bundleRelease* && $* == *:admin:lintRelease* && $* == *-PsyncularNativeArchive=* ]]
EOF
chmod +x gradlew
PLAY_APP=admin REUSE_NATIVE=true RELEASE_VERSION_NAME=2.0 bash "$build"
mkdir wrong-run wrong-sha damaged
if GITHUB_RUN_ID=43 RUNNER_TEMP="$PWD/wrong-run" bash "$script" restore-native; then exit 1; fi
if GITHUB_SHA=def RUNNER_TEMP="$PWD/wrong-sha" bash "$script" restore-native; then exit 1; fi
head -c 80 first/syncular.gpg > truncated
mv truncated first/syncular.gpg
if RUNNER_TEMP="$PWD/damaged" bash "$script" restore-native; then exit 1; fi
test ! -e damaged/play-symbols

rm -rf apps/mymada/build/outputs
echo tampered >> saved/bundle/release/app-release.aab
export RUNNER_TEMP="$PWD/changed"
mkdir changed
if bash "$script" restore; then echo 'Accepted changed AAB' >&2; exit 1; fi
