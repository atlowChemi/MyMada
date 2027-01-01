# דיווחי מד"א — MyMada

Android emergency-notification and field-tools app for MDA volunteers. Maintained
application and test code is Kotlin; Compose owns feature content, with native
widgets, WebView, Fragments and Android components retained where needed.

## Repository layout

- `apps/mymada/` — the volunteer Android app, named for the product rather than
  the platform. Gradle's `:app` project maps here in `settings.gradle`; run the
  wrapper from the repository root. APKs, bundles and reports are written under
  `apps/mymada/build/`.
- `public-assets/` — public PDFs and privacy pages, published independently to R2.
- `packages/syncular-android/` — standalone Syncular JNI/Kotlin binding;
  [native build and tests](packages/syncular-android/README.md).
- `packages/ui-android/` — shared Compose home layout and tiles; apps supply
  localized labels, artwork, colors, toolbar actions and banner content.
- `services/backend/` — TypeScript/Syncular Worker foundation;
  [pnpm, tsrs and cf development](services/backend/README.md).
- `.github/` — repository workflows and their scripts.
- `docs/` — cross-repository development and testing documentation.

As they are introduced, the admin app and web app belong under `apps/`,
reusable libraries under `packages/`, and further
Workers, server-owned sync schemas and SQL migrations under `services/backend/`.
Extract shared Compose components when both Android apps use them. Gradle, Cargo
and the backend's package manager can own their respective builds; run Android
commands below from the root. See the existing GitHub project for execution order.

## Automatic testing releases

Set repository variable `AUTO_TESTING_RELEASES=true` after installing the
release workflows. Leave it unset to keep manual dispatch only. Once enabled,
after **Android build** succeeds for a push to `master`, [Android testing
releases](.github/workflows/android-auto.yml) checks each app's release inputs
since its last testing tag (initial baseline `6066313b`). Shared Android changes
count for both apps. Both uploads go to **internal testing**. Configure the
MyMada internal tester list and opt in through Play Console's tester link.
Set `AUTO_TESTING_RELEASES=false` to pause both automatic uploads. This leaves
manual promotions enabled. Enable Admin internal testing
by setting repository variable `ADMIN_INTERNAL_UPGRADE_VERIFIED=true` after
verifying an in-place update. Production requires separate approval.

When both apps publish in one automatic run, Admin reuses MyMada's native
archive and matching symbols, encrypted with `BETA_RETRY_KEY` and bound to
the run and commit. Each signed bundle is verified independently. Admin
builds Syncular locally when no shared artifact exists; a failed restore
stops publication.

The publisher combines each app's Hebrew and English notes from the hidden PR
footers in `AGENTS.md`. Changed files determine release eligibility. Internal
changes and notes for the other app contribute no text. Older unscoped notes
follow the original file selection. When either language exceeds 500 characters,
internal testers get the most recent complete PR entries that fit in both languages.
Actions lists the contributing PRs and MyMada’s GitHub draft keeps the full text. Inspect
failed runs in Actions before retrying. If the Play release and Git tag
disagree, reconcile the published source revision before another submission.

For automatic releases, or manual `publish-beta` / `publish-admin` with both
version fields blank, the publisher selects the next code above all Play
tracks, bundles and APKs for that app. `MYMADA_VERSION` (default `4.0.0`)
and `ADMIN_VERSION` (default `2.0`) control the installed versions. MyMada
keeps the same proposed beta number until a prerelease is published. For
example, internal builds 12837 and 12838 can both be `4.0.0-beta.12`. Once
beta.12 is published on GitHub, the next draft proposes beta.13 even while
Play reviews beta.12. Each base version starts at beta.1.
Successful submissions create immutable `v4.0.0-beta.12-build.12838` or
`admin-v2.0-14` style tags. Tags record submission;
check Play for approval and availability.

If Play rejects an automatic commit with `CHANGES_ALREADY_IN_REVIEW`,
Actions reports a warning and discards the uncommitted edit. It leaves the
current review alone and creates no tag or prerelease. The next successful
`master` push retries outstanding changes from the last testing tag, including
any newer merges. Unknown commit outcomes still require inspection.

After MyMada internal submission the prerelease job verifies the Play-signed
universal APK and updates one GitHub draft with the new candidate tag, APK
and SHA-256 file. Admin receives no GitHub release. The draft title and Play
label omit the build suffix. Published prereleases stay
separate. Wait for the job to finish before editing or publishing the draft.
If APK generation is delayed, retry only the failed prerelease job.

If an automatic submission created the beta tag but the prerelease needs a
workflow fix, run **Android Play** on `master` with `recover-prerelease` and
the original automatic release run ID in `original_run`. Do this within seven
days while that attempt's beta receipts exist. Check the included PR descriptions
first: recovery reads their current text for the original commit range. It verifies
the original submission, tag and Play APK and restores the GitHub draft and
promotion record. Older open-testing submissions recover a published prerelease.
Recovery never rebuilds or submits a Play edit.

### Promote a MyMada candidate

The draft collects MyMada changes since the last stable tag (for the first
native release, since PR release notes began). Edit the text under `## עברית`
and `## English` for Play. Keep both headings and `## Changes` on their own
lines. Keep the generated section and hidden marker intact. Once you edit
the summary it stays fixed as the draft rolls forward; review newly accumulated
changes below it before publishing. Provide 1–500 characters per language.
For an older prerelease, add the same three headings before promotion.

After checking the build, a repository admin can:

- Publish the draft with **Set as a pre-release** checked for open testing.
- Publish it unchecked for direct production, or uncheck it on an existing
  published prerelease for production. Approve the `play-production` job
  separately after checking the candidate, notes, current review and rollout.

Keep the candidate tag and both assets intact. Only the two editable language
sections go to Play. If validation fails, fix the description and rerun the
failed promotion from Actions. Publishing on GitHub makes the APK public
immediately, even when Play submission fails or approval is pending.

Keep `PLAY_PRODUCTION_ENABLED` unset until release acceptance and production
access are approved. Configure a separate `play-production` GitHub environment
restricted to `master` with required reviewers. Set its
`PLAY_PRODUCTION_WORKLOAD_IDENTITY_PROVIDER` and `PLAY_PRODUCTION_SERVICE_ACCOUNT`
to an identity restricted to MyMada production and the `android-promote.yml`
workflow on `master` in this environment. Keep the testing account testing-only.
Production defaults to 100% of eligible users. For a staged rollout, set
`PRODUCTION_ROLLOUT_PERCENT` to an integer from 1 to 99. Enable promotion
by setting repository variable `PLAY_PRODUCTION_ENABLED=true`.

Both promotions require the original Actions record (retained for up to 90 days)
and matching Play bundle digest. They reuse that bundle without rebuilding or
uploading symbols. Production must advance the production version code; a newer
testing build is allowed. Open testing must advance both open testing and
production. Neither promotion cancels an existing review. Production submission
retargets the GitHub release to the stable tag and preserves the candidate tag.
Verify review and availability separately in Play Console.

If submission is uncertain, inspect Play before retrying. Retry only finalization
if submission succeeded and GitHub failed. Restore the prerelease flag if
promotion was declined. For staged releases monitor crashes and upgrade reports
before increasing the percentage in Play Console. Halt a faulty rollout there;
users already updated need a higher-code fix. Increment `MYMADA_VERSION` before
the next beta series and test the fix before promoting again.

## MyMada beta build

Run [Android Play](.github/workflows/android-publish.yml) on `master` with
`build-beta`, a proposed version code and a Play release name such as `4.0.0-beta.9`.
Both MyMada build and publish operations embed `4.0.0` as the Android version
so the tested bundle can later move to production unchanged. The numeric
version code distinguishes builds; the beta suffix stays in Play Console.
Use `inspect` separately to check Play inventory. The build does not reserve a
code, open a Play edit or upload to Crashlytics. It verifies the upload signer,
the Crashlytics NDK runtime and all eight Syncular libraries against private
symbols from the same build. Actions retains the signed AAB, checksum, source
revision, native archive metadata, build IDs and R8 mapping for seven days.
The private symbols are discarded, so this build cannot be promoted.

### Submit a MyMada internal candidate

For manual internal delivery, select `publish-beta` on `master` with a fresh version code,
beta name and optional Hebrew and English notes. The `production` environment
must have `BETA_RETRY_KEY` (32 independent random bytes as lowercase hex).
Keep that key stable while runs are retryable. The workflow validates the Play
bundle and native metadata, uploads native symbols and the embedded R8 mapping
to Crashlytics, then submits the same edit. An existing review blocks submission.
Check Play Console for approval and tester availability.

For a partial failure, inspect Play first, especially after a lost commit
response. Once safe, **re-run the original Actions run** within seven days.
It restores the signed AAB and encrypted private inputs, verifies them again,
checks Play inventory and skips confirmed Crashlytics uploads for that digest.
An interrupted upload without a receipt can repeat. A matching bundle already
on internal testing needs no submission. If the candidate was never saved or has expired,
the rerun stops. Check inventory before authorizing a fresh dispatch.

## Admin internal testing

In GitHub Actions, run [Android Play](.github/workflows/android-publish.yml) on
`master`. Choose `inspect-admin` to check `atlow.mymadaadmin` inventory and track
status. Resolve existing internal drafts in Play Console before publishing.
For `validate-admin` or `publish-admin`, enter a version code above the inventory
maximum, a version name such as `2.0`, and optional Hebrew release notes.
Validation uploads to a temporary edit without committing. Publishing builds
afresh, verifies the signed bundle and matching native symbols, validates the
edit and commits to **internal testers only**. If a commit response is lost,
inspect Play before attempting another release.

The `production` environment supplies `ADMIN_UPLOAD_KEYSTORE_BASE64` (PKCS12,
alias `mymada-admin-upload`) and `ADMIN_UPLOAD_KEYSTORE_PASSWORD`. The existing
Play OIDC service account needs app-level read and testing release permissions
for Admin. Actions retains the same build records as for MyMada; private
native symbols go directly to Play.

## Development

Use JDK **17**, Android SDK platform **37** (`platforms;android-37.0`), build-tools
**37.0.0** and platform-tools. Install packages and accept licenses with Android
Studio or `sdkmanager`. Set `JAVA_HOME` and `ANDROID_HOME`, or put `sdk.dir` in an
untracked `local.properties`.

The checked-in wrapper uses Gradle **9.6.0**, AGP **9.5.0**, built-in Kotlin and
Compose compiler **2.4.21**. Minimum Android is **API 24**; compile/target are **37**.
Java bytecode targets 17 and Kotlin inherits that target. No separate Kotlin
Android plugin is needed. Dependency versions remain in the Gradle files.

```sh
JAVA_HOME="<JDK17>" ANDROID_HOME="<SDK37>" ./gradlew \
  :app:assembleDebug :app:assembleDebugAndroidTest \
  --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g'
```

Before installing or launching, follow the [local testing precautions](AGENTS.md#local-testing-pitfalls).
The checked-in Firebase configuration is not authorization for production traffic.
Debug builds use an automatically generated local debug key and demo ad IDs.
Different signing keys cannot update an existing installation in place; use an
owned disposable emulator for development.

### Access requests and activation

The app uses silent Firebase anonymous authentication, native Syncular request/history
replicas and online redemption through `/api/requests`. `-PbackendUrl=https://<host>` selects an HTTPS backend origin
and the matching `/activate` App Link host; the default is the production Worker.
Changing this URL does not isolate the Firebase SDKs: use separately authorized
nonproduction Firebase configuration for live staging checks.

Both apps allow Android backup. Installation markers, Syncular databases,
Firebase sessions, push registrations and the dispatch cache stay device-local.
MyMada backs up preferences and history. Encrypted cloud backups (API 28+)
and Android 12+ device transfers can also carry a recovery credential and
pending work. The source phone must have run this version online before backup.
Recovery needs connectivity: the new phone gets a fresh installation ID and
restores the same Firebase owner, without signing out the original phone.
Without a usable credential, a fresh installation gets a new anonymous owner.
Admin uses Google sign-in and reloads current permissions from the server.
Existing local activation survives upgrades. Legacy request keys are retained
as compatibility data but cannot redeem or block a fresh submission.

App Links carry `id` and `token` in the fragment and redeem through authenticated
POST, never GET or push payloads. The backend serves `/.well-known/assetlinks.json`
for the production package and maintainer-supplied Play signing fingerprint;
debug signing is deliberately excluded. Deploy the association on the configured
link host before verifying OS link handling with a Play-signed build.
After initial identity setup, submissions queue durably offline and private history
is available from the local replica. Shared sync ownership, authentication and
Android scheduling are described in [the backend guide](services/backend/README.md#native-offline-consumers).

### Private chat

Chat uses the same silent Firebase UID and persisted Syncular runtime at `/chat`,
with schema **4** (including the v3 chat tables). The backend must serve v4 before
distributing this client; its v2/v3 compatibility window continues serving older replicas. Regenerate
`apps/mymada/src/main/assets/sync-schema.json` with the backend's
`scripts/client-schema.ts --write` command when the shared schema changes.
Queued messages are local optimistic rows; only server receipts establish acceptance.
Notification hints wake sync and open the conversation, independently of token rotation.
Opening the app queues initialization in the background; opening chat is not required.
The updated app must execute at least once: installing a store update alone does not
run migration. The retained `Settings.chatIdentity` (falling back to the pre-upgrade
`fcm`) is used for one durable legacy claim. A terminal `claim_unavailable` receipt
queues a separate idempotent `open` for the caller's own room; it never retries the
claim or exposes another owner's history. Other terminal failures remain errors.
The saved display name is retained when the server has no name. Complete retention prerequisites
in the [backend chat contract](services/backend/README.md#private-chat-contract)
before rollout; this migration never reads Firebase chat data directly.

## Maintainer references

- [Historical migration decisions](https://github.com/atlowChemi/MyMada/issues/19#issuecomment-6624636403)
  are archived in the closed assessment issue; current behavior lives in code and tests.
- [Agent guidance](AGENTS.md): workflow rules and non-obvious testing precautions.
- [GitHub project](https://github.com/users/atlowChemi/projects/1): execution order
  and prerequisites; [assessment #19](https://github.com/atlowChemi/MyMada/issues/19)
  and [parity #35](https://github.com/atlowChemi/MyMada/issues/35) own feature decisions
  and acceptance. Historical run receipts belong in owning issues/PRs and external
  evidence archives, not a second roadmap in these docs.

The app has one module. Activities/Fragments own lifecycle and installed entry
points; ViewModels, SavedStateHandle and saveable state own UI drafts. Platform
permissions and SDK work stay outside Compose content. The RN runtime/build
workflow is removed; retained RN component identities preserve upgrades.

Release outputs are optimized but unsigned until signing continuity is established.
Version code `12828` is a development value: verify the published maximum before
release. Production-signed native/RN upgrades are deferred to
[release readiness #11](https://github.com/atlowChemi/MyMada/issues/11), not proved
by local debug signing. CI follows the working local baseline under
[#13](https://github.com/atlowChemi/MyMada/issues/13).
