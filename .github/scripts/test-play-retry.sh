#!/usr/bin/env bash
# Offline, with disposable artifacts and a local replacement for gh.
set -euo pipefail
script="$PWD/.github/scripts/play-beta-candidate.sh"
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
rm -rf apps/mymada/build/outputs
echo tampered >> saved/bundle/release/app-release.aab
export RUNNER_TEMP="$PWD/changed"
mkdir changed
if bash "$script" restore; then echo 'Accepted changed AAB' >&2; exit 1; fi
