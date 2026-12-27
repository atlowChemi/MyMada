# Syncular Android binding

JNI/Kotlin binding for Syncular **0.112.0**, pinned to
`60c0851d20fdd3b8342b859f3d9f9c0a6799d2f8`. Uses JDK17 and Android API24+;
does not require desktop Java FFM. The volunteer app consumes this module through
its shared `AppSync` runtime. A checked-in FFI patch exposes the upstream core's
split-phase rounds and handshakes without changing the C ABI. It also makes
`local-authority` opt-in. Both apps use remote sync with local SQLite replicas;
Android builds reject `localAuthorityPath` rather than hosting a sync authority.

## Build

Normal builds use the root Android prerequisites and download a SHA-256-pinned
four-ABI ZIP from GitHub Packages (Maven), cached by Gradle for offline reuse.
Native bundles do not create entries on the app's Releases page.

GitHub requires authentication even for public Maven packages. Set
`githubPackagesUser` and `githubPackagesToken` in your private
`~/.gradle/gradle.properties` (a classic PAT with `read:packages`), or supply
`GITHUB_ACTOR` and `GITHUB_TOKEN`. CI uses its built-in token with `packages: read`.
Fork workflows may need package access granted or a local source build.

```sh
./gradlew :syncular-android:assembleRelease :syncular-android:testNativeBundleVerification
```

For native changes, use Rust **1.98.0** and NDK **30.0.16248370**.
Native output is generated locally, never committed. The pinned input hash covers
the bridge, FFI patch and build script, which pins upstream (including Cargo.lock), tools,
API level and flags. A stale pin fails rather than using incompatible libraries.

```sh
git clone https://github.com/syncular/syncular.git /your/cache/syncular
git -C /your/cache/syncular checkout 60c0851d20fdd3b8342b859f3d9f9c0a6799d2f8
rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android
export SYNCULAR_SOURCE=/your/cache/syncular
export ANDROID_NDK_HOME=/your/sdk/ndk/30.0.16248370
bash packages/syncular-android/build-native.sh test
bash packages/syncular-android/build-native.sh
./gradlew :syncular-android:assembleRelease :syncular-android:assembleDebugAndroidTest :syncular-android:lint -PsyncularNativeSource=local
```

The AAR contains ARM64, ARMv7, x86 and x86_64 libraries; builds fail if any are
missing. Cargo uses upstream's locked dependencies. The build supports macOS and
Linux. Both 64-bit Rust cores and JNI bridges must satisfy 16 KB ELF alignment.

### Private native symbols

The deployed legacy pin has **no matching symbols**. During the producer transition
only its exact archive and input hashes are accepted alongside the new build
recipe. Normal builds use the committed package. The protected Android Play
workflow builds both apps from source with matching symbols. MyMada's
`build-beta` operation verifies the signed bundle without submitting it.

Use `bash packages/syncular-android/build-native.sh verify-release` to build and
check both consumers in the same job as the native link. This requires the
Android build prerequisites as well as the producer toolchain. It builds a
candidate ZIP and lock, then passes those and `-PsyncularSymbolsDir` (absolute
private directory) to Gradle. This enables Crashlytics NDK only in MyMada and
requires matching symbols before `preBuild`. Omitting the property retains
the ordinary Java-only configuration, including for the legacy pin.

The rehearsal excludes mapping upload, rejects upload/publish tasks and checks
the packaged libraries in the MyMada debug APK and both apps' release APKs and
AABs. It does not sign or publish a release. For beta or production, keep the
exact verified binaries and their private directory together until Play and
Crashlytics have received matching symbols in the protected publishing job.
Do not promote a disposable CI candidate or attempt to recreate its symbols.

Local `build-native.sh` prints a fresh private directory under `build/` containing
the eight unstripped ELFs and a SHA-256/build-ID manifest. Keep them together in
approved private storage **before cleaning**. They can expose source paths and
function names. Never commit, cache or attach plaintext companions to artifacts.
Only protected `publish-beta` retains an encrypted copy for same-run retries
for seven days. Hosted builds remove plaintext intermediates. Only stripped
copies enter `build/native`.

With the pinned NDK LLVM `bin` first on `PATH`, check the same-link companions
against a fresh extraction of the actual APK (`lib/`), AAB (`base/lib/`) or native
ZIP (`native/`). Use the directory directly containing the four ABI directories:

```sh
ruby packages/syncular-android/native/verify-symbols.rb "$private" "$abi_root"
bash packages/syncular-android/native/test-symbols.sh
```

Never regenerate the manifest for an existing artifact. Development packages
contain stripped libraries only. For new Play releases, build the deployment
libraries and private symbols together in the protected job (#16), verify the
signed artifact against that set and retain them through upload. A rebuild is
not evidence for a previous link.

### Publish a native version

CI compares the current native input hash (listed in `native-bundle.gradle`) with
the committed pin. Matching inputs reuse the package; missing, invalid or stale
pins automatically build and test a candidate for all four ABIs. Kotlin-only and
checksum-update PRs reuse the package. Manual `rebuild_native=true` is only a
force-rebuild override.
The application workflow also builds a candidate for stale inputs and passes its
exact archive and lock to offline emulator jobs. This permits app-level acceptance
before publication; it does not replace the committed package pin.

PRs test candidates without publishing. The `master` workflow builds and tests
the candidate, then publishes the stripped development package
`dev.mymada:syncular-android-native:<archive-sha256>@zip` and opens a checksum-update
PR. Only this trusted job receives package/repository write permissions. Existing
package versions are downloaded and checked rather than overwritten on retries.
The bot explicitly dispatches binding checks and Android build/tests/lint on its
pin branch because `GITHUB_TOKEN`-created PRs do not trigger PR workflows.
Review and merge the pin PR to make ordinary local builds reuse the new package;
until then, changed native inputs require a local source build.

Never overwrite a version:
changed bytes require a new checksum/version. GitHub release immutability does
not apply to Maven packages; the committed SHA-256 detects replaced bytes.
The archive includes the upstream license; transitive license review remains
required before app distribution.

Run instrumentation only on an isolated disposable device:

```sh
ANDROID_SERIAL=<isolated-serial> ./gradlew :syncular-android:connectedDebugAndroidTest
```

For host-only regressions, `SYNCULAR_SOURCE=<clean-pin> bash
packages/syncular-android/build-native.sh test` applies the patch to an exported
checkout and runs upstream FFI tests, loopback split-phase tests, and both app
subscription regressions. It needs Rust but no NDK. Subscription checks call the
real C ABI with the app schema and disposable SQLite; they make no transport calls.
They reproduce the rejection of combined unrelated
scope variables, then checks separate owner/room units and durable claim enqueue.
Each subscription unit must cover a table declaring all its variables. Use
`subscribeMany` for unrelated scope families, rather than combining them in one unit.
The dictionary check covers its v6 schema, separate owner/public subscriptions,
and persisted full-value proposals without publication.
`ReplicaSpec.schemaAsset` lets a newly adopted schema use its own asset without
upgrading existing chat/access databases. Generate assets with the backend's
Reylo-enabled `scripts/client-schema.ts`; retain the versions still used by other
replicas and the other app.

Tests use synthetic databases in the test package and loopback-only transport.
They cover Hebrew/emoji roundtrip, retained outbox after reopening, command errors,
credential refusal/provider failure, shutdown with an outstanding header request,
event-poll cancellation, repeated close and calls after close.

CI builds all four ABIs, checks 16 KB ELF/APK alignment, and runs the binding on
isolated API24 x86/x86_64 and API37 x86_64 emulators. Device and run-specific
acceptance evidence belongs in the owning PR.

## Ownership and authentication

`SyncReplica` wraps persisted client creation and realtime event draining with
explicit `close()`. It accepts the schema, database path, transport, credential
callback and a change callback; it has no feature or Firebase dependency. The app's
`AppSync` supplies identity-scoped ownership and Android scheduling.

Use `SyncularClient(config) { question -> freshHeadersOrNull }` with `use` or
explicit `close`. Call `command("create", ...)` with the schema, client ID and
app-private database path, then use the upstream JSON command surface.
Native state operations are serialized per client; multiple clients own independent handles.
Call commands and close off the Android main thread. Do not open the same database
concurrently from separate clients.

For responsive local work, give `SyncReplica` a single-thread `owner` executor
and call `syncAsync(network, realtime)` with a separate, single-thread I/O
executor per replica. Handshakes use a separate, coalesced connection executor and
do not delay the round result or the next outgoing round. Run compound local tasks on that same owner. Prepare/apply,
realtime draining and local read/write tasks share the owner; round/segment I/O,
credential waits and WebSocket upgrades do not. Keep the executors alive until
pending futures settle or the replica closes. `close()` may wait for an outstanding
HTTP request; never close on the UI thread.

The legacy `sync()` and raw `command("sync")`/`connectRealtime` remain blocking.
The split commands are prepare/exchange/apply/cancel for `SyncRound` and
`RealtimeConnect`; every prepared token must be applied or cancelled. Prefer the
Kotlin wrapper, which handles continuations, cleanup and one expired-socket
reauthentication retry.

The first split prepare opts the handle into owner-driven realtime draining.
Ordinary local commands and prepare no longer apply buffered deltas; the event
pump must dispatch `drainRealtime` on the owner. Apply/cancel, legacy blocking
network commands and context-reset commands remain drain points. Handles that
never use split prepare retain the upstream automatic drain behaviour.

The dedicated header thread receives each transport header question, including
`rejected` headers after HTTP401. Supply current credentials, refresh on rejection,
or return null to refuse. Provider exceptions fail that request closed. Never
call client methods from the callback; bound its own network/token-fetch timeouts,
because shutdown waits for it to return. Credentials are not logged or cached by
this wrapper.

Poll events while realtime is connected, handling `realtime-wake` with a
`drainRealtime` command. `SyncReplica` also forwards native `sync-intent` events
to `syncRequested(delayMillis)`; production consumers must schedule those requests
(zero for interactive work, the supplied delay for background retries), coalescing
bursts and honoring lifecycle/connectivity. Draining the socket alone does not
perform the requested pull. `SyncWakeScheduler` provides deadline coalescing.
`SyncRefresh` coalesces running asynchronous rounds while retaining a dirty request
made during I/O. Do not return only the old in-flight result for a new mutation.
Successful outcomes with nonempty `report.bootstrapping` also need another round;
the native core does not emit a wake for that case.
Application scheduling, background execution, schema
migration and business models belong to consumers. The binding does not implement
server authorization: real identity, scope/revocation checks and deployed backend
acceptance remain prerequisites for production migration (issue #8).

## Upstream

The pinned [`rust/ffi.h`](https://github.com/syncular/syncular/blob/60c0851d20fdd3b8342b859f3d9f9c0a6799d2f8/rust/ffi.h)
defines the eight C symbols and ownership contract used here. Read that version
when updating; older five-symbol examples omit the header pump and begin-close.
Syncular is Apache-2.0 licensed. Review bundled Rust dependency licenses before
distributing the native libraries in a production app.
