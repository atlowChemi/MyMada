# Syncular Android binding

Small blocking JNI/Kotlin binding for Syncular **0.112.0**, pinned to
`60c0851d20fdd3b8342b859f3d9f9c0a6799d2f8`. Uses JDK17 and Android API24+;
does not require desktop Java FFM. The volunteer app consumes this module through
its shared `AppSync` runtime.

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
the bridge and build script, which pins upstream (including Cargo.lock), tools,
API level and flags. A stale pin fails rather than using incompatible libraries.

```sh
git clone https://github.com/syncular/syncular.git /your/cache/syncular
git -C /your/cache/syncular checkout 60c0851d20fdd3b8342b859f3d9f9c0a6799d2f8
rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android
export SYNCULAR_SOURCE=/your/cache/syncular
export ANDROID_NDK_HOME=/your/sdk/ndk/30.0.16248370
bash packages/syncular-android/build-native.sh
./gradlew :syncular-android:assembleRelease :syncular-android:assembleDebugAndroidTest :syncular-android:lint -PsyncularNativeSource=local
```

The AAR contains ARM64, ARMv7, x86 and x86_64 libraries; builds fail if any are
missing. Cargo uses upstream's locked dependencies. The build supports macOS and
Linux. Both 64-bit Rust cores and JNI bridges must satisfy 16 KB ELF alignment.

### Publish a native version

CI compares the current native input hash (`bridge.c` and `build-native.sh`) with
the committed pin. Matching inputs reuse the package; missing, invalid or stale
pins automatically build and test a candidate for all four ABIs. Kotlin-only and
checksum-update PRs reuse the package. Manual `rebuild_native=true` is only a
force-rebuild override.

PRs test candidates without publishing. After merge, the `master` workflow builds
and tests the candidate, then publishes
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

For a host-only chat subscription regression, build the same pinned core with
`cargo build --locked -p syncular-ffi --features native-transport` from its `rust/`
directory, then run `ruby packages/syncular-android/test-chat-subscriptions.rb
/path/to/rust/target/debug/libsyncular.dylib` from this repository (use `.so` on Linux).
This calls the real C ABI with the app schema and a disposable SQLite database;
it makes no transport calls. It reproduces the rejection of combined unrelated
scope variables, then checks separate owner/room units and durable claim enqueue.
Each subscription unit must cover a table declaring all its variables. Use
`subscribeMany` for unrelated scope families, rather than combining them in one unit.
Add `dictionary` to that host command to check the dictionary v6 schema, separate
owner/public subscriptions, and persisted full-value proposals without publication.
`ReplicaSpec.schemaAsset` lets a newly adopted schema use its own asset without
upgrading existing chat/access databases. Generate assets with the backend's
Reylo-enabled `scripts/client-schema.ts`; retain the versions still used by other
replicas and the other app.

Tests use synthetic databases in the test package and loopback-only transport.
They cover Hebrew/emoji roundtrip, retained outbox after reopening, command errors,
credential refusal/provider failure, shutdown with an outstanding header request,
event-poll cancellation, repeated close and calls after close.

Verified locally on isolated ARM64 emulators: API24 (4 KB), API36 (4 KB), and
API37 (16 KB, confirmed with `getconf PAGESIZE`); all four tests pass on each.
All four ABIs compile; both 64-bit cores/bridges have 16 KB ELF LOAD alignment,
and the test APK passes `zipalign -c -P 16 4`. Debug/release lint and release AAR
assembly pass. CI repeats the build and runs API24 x86/x86_64 and API37 x86_64.
ARMv7 execution and physical-device acceptance remain unverified.

## Ownership and authentication

`SyncReplica` wraps persisted client creation and realtime event draining with
explicit `close()`. It accepts the schema, database path, transport, credential
callback and a change callback; it has no feature or Firebase dependency. The app's
`AppSync` supplies identity-scoped ownership and Android scheduling.

Use `SyncularClient(config) { question -> freshHeadersOrNull }` with `use` or
explicit `close`. Call `command("create", ...)` with the schema, client ID and
app-private database path, then use the upstream JSON command surface.
Commands are serialized per client; multiple clients own independent handles.
Call commands and close off the Android main thread. Do not open the same database
concurrently from separate clients.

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
