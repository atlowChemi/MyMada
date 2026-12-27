#!/usr/bin/env bash
# Only the protected workflow can seal or restore a publishing candidate.
set -euo pipefail
umask 077
[[ ${BETA_RETRY_KEY:-} =~ ^[0-9a-f]{64}$ ]] || { echo 'Expected a 32-byte hex beta retry key' >&2; exit 1; }
out=apps/mymada/build/outputs
dir="$out/bundle/release"
archive="$dir/private.gpg"
tmp=${RUNNER_TEMP:?}
gpg=(gpg --batch --no-symkey-cache --pinentry-mode loopback --passphrase-fd 3)
key=$BETA_RETRY_KEY
unset BETA_RETRY_KEY
touch "$tmp/beta-receipts.jsonl"
case "$1" in
  seal)
    cp "$out/../generated/res/injectCrashlyticsMappingFileIdRelease/values/com_google_firebase_crashlytics_mappingfileid.xml" "$tmp/mapping.xml"
    cp "${GRADLE_USER_HOME:-$HOME/.gradle}"/caches/modules-2/files-2.1/com.google.firebase/firebase-crashlytics-buildtools/3.0.8/*/*.jar "$tmp/buildtools.jar"
    printf '%s %s %s\n' "$GITHUB_RUN_ID" "$GITHUB_SHA" "$(sha256sum "$RELEASE_BUNDLE")" > "$tmp/candidate"
    tar -C "$tmp" -czf - play-symbols mapping.xml buildtools.jar candidate |
      "${gpg[@]}" --symmetric --cipher-algo AES256 --compress-algo none -o "$archive" 3<<<"$key"
    ;;
  restore)
    gh run download "$GITHUB_RUN_ID" -n "play-publish-beta-$RELEASE_VERSION_CODE-$GITHUB_SHA-$GITHUB_RUN_ID" -D "$out"
    "${gpg[@]}" --decrypt -o "$tmp/candidate.tar.gz" "$archive" 3<<<"$key"
    tar -C "$tmp" -xzf "$tmp/candidate.tar.gz"
    rm "$tmp/candidate.tar.gz"
    test "$(cat "$tmp/candidate")" = "$GITHUB_RUN_ID $GITHUB_SHA $(sha256sum "$RELEASE_BUNDLE")"
    test "$(cat "$dir/source-commit.txt")" = "$GITHUB_SHA"
    latest=$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID/artifacts" --paginate \
      --jq '.artifacts[].name | select(startswith("beta-receipts-"))' | sort -V | tail -1)
    if [[ -n $latest ]]; then
      gh run download "$GITHUB_RUN_ID" -n "$latest" -D "$tmp/previous"
      cp "$tmp/previous/beta-receipts.jsonl" "$tmp/beta-receipts.jsonl"
    fi
    ;;
  *) exit 1 ;;
esac
