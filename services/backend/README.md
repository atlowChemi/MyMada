# Backend foundation

Synthetic private-record sync for #8. No volunteer app consumes this service yet.

## Local checks

Use Node **26.15.0** and **pnpm 12.28.0** from the repository root:

```sh
pnpm install --frozen-lockfile
pnpm backend:check
pnpm backend:test
pnpm --filter @mymada/backend dev
```

`check` runs Oxfmt and `oxlint --type-aware --type-check`, with pinned
**tsrs 7.1.0-rc.3** as Oxlint's type-aware backend. `pnpm --filter @mymada/backend format`
applies formatting. All maintained backend TypeScript (source, tests, scripts and
configuration) is included. `test` builds with **cf 1.0.0**
and runs Node tests against the resulting Worker in Miniflare/workerd, using
isolated D1, R2 and SQLite Durable Objects. Tests generate disposable signing
keys and replace Google's signing-certificate, OAuth and account-lookup responses
only in the test runtime. They never
call Firebase or provision remote resources.

## Identity and data contract

Hono owns the Worker entrypoint. `GET /api/me` uses the same Firebase
authentication as sync and returns only `{ "uid": "..." }`; missing, invalid,
disabled or revoked credentials receive HTTP 401. Unknown `/api/*` routes
receive HTTP 404. Custom API endpoints belong in this route space and must add
their own operation-specific authorization; identity alone grants no admin rights.
Other requests pass directly to Syncular, preserving its binary protocol and
native WebSocket upgrade handling. The built-Worker test covers both route paths.

Firebase Admin SDK `verifyIdToken(token, true)` verifies signatures, project,
expiry, account disablement and revocation. Additional guards enforce valid
issuance/authentication times and reject Syncular's reserved wildcard UID.
Anonymous Firebase users are valid identities. Token claims do not grant
approval or administrator privileges.

Syncular limits authentication contexts to 256 bytes. We carry only the verified
`[auth_time, exp]` values; Syncular separately carries the verified UID. Neither
the UID nor context comes from client identity headers. Scope resolution checks
expiry and calls Admin SDK `getUser(uid)` to recheck disablement and compare
`auth_time` with `tokensValidAfterTime`. Failed/unavailable lookups grant no
access; successful account-state results are not cached. No user bearer tokens
or refresh tokens are stored in D1.

The coordinator refreshes existing socket registrations before incoming requests
and messages, and at each 30-second heartbeat alarm, including after hibernation.
Idle revocation therefore has alarm/lookup latency, not an instantaneous
disconnect guarantee. A revoked socket loses its grants; subsequent sync rounds
return `sync.auth_required`. The connection may remain open for control messages.
Per-socket lookups are deliberately uncached and currently linear in socket count.

The server chooses partition `synthetic-v1` and derives the sole allowed
`owner_id` from the verified subject. Syncular checks old and new row scopes.
Client identity headers, requested scopes and row IDs do not grant authority.
The only table is `private_notes(id, owner_id, text)`, for synthetic data.
Each partition's Durable Object serializes D1 sync rounds. R2 holds private
bootstrap segments; it is separate from the public assets bucket.

Syncular 0.112.0 remains protocol-compatible with the standalone Android binding.
Its versioned `D1ServerStorage.ensureSchema`/`migrateSchema` owns internal SQL
migrations; the schema is versioned in `src/schema.ts`. The integration test
applies that migration twice before sending requests. There is no HTTP `/setup`
or admin endpoint. Product-table/data migrations belong here when introduced.
Host-owned migrations are applied separately. `0001_auth_sessions.sql` records
the earlier deployed schema; `0002_drop_auth_sessions.sql` removes that obsolete
credential table. Apply 0002 only after deploying the SDK version. Existing
sockets using old token-hash contexts must reconnect with a valid ID token.

## Configuration and acceptance boundary

`development` and `staging` have separate Worker/database/bucket names.
The default build explicitly selects staging; production is not configured.
`cf build` validates locally without credentials or deployment.

Local checks cover forged/expired/wrong-project tokens, own-record push/pull,
cross-user creation/overwrite/delete/read attempts, wildcard requests and forged
internal headers. Scope resolution also refuses an expired authentication context.

Staging is deployed at <https://mymada-backend-staging.chemiatlow.workers.dev>:
Worker `mymada-backend-staging`, D1 `mymada-backend-staging-sync`,
private R2 `mymada-backend-staging-segments`, and `Coordinator` Durable Objects.
It uses Firebase project `project-3918384647339420127`. Deployed version
`65fc05a1-765a-4adb-9c55-0b396979a602` includes Hono and Firebase Admin.
The dedicated `mymada-backend-staging` service account has custom role
`mymadaBackendAuthReader`, containing only `firebaseauth.users.get`.
Its credential is stored as the `FIREBASE_SERVICE_ACCOUNT` Worker secret.
Migration 0002 has removed the obsolete `auth_sessions` table in staging.

The December 10 SDK acceptance run passed authenticated `/api/me`,
real anonymous two-identity push/pull,
cross-user read/write rejection, WebSocket delivery/reconnect, refresh-token
exchange, disabled-account denial on HTTP and an existing socket, and revoked
ID/refresh-token denial. The successful run removed its records and both Auth
identities. Earlier failed runs can leave synthetic sync history in staging.

This is **not production migration acceptance**. Conflict/background/device
acceptance, app credential-refresh integration and feature-specific authorization
remain. Historical ownership, volunteer approval and admin policy are tracked in
the existing feature issues. No legacy data migration is included.

## Deploy and repeat staging acceptance

```sh
pnpm --filter @mymada/backend exec cf deploy --mode staging --secrets-file /private/path/staging-secrets.json
pnpm --filter @mymada/backend exec cf d1 migrations apply 9bf2b78b-99a0-4386-8ebc-721c56673885 --mode staging
```

The SDK version requires `FIREBASE_SERVICE_ACCOUNT`, a JSON-string secret with
the service account's `project_id`, `client_email` and `private_key`. Use a
dedicated account restricted to Firebase Auth user reads (`firebaseauth.users.get`);
the deployed Worker needs no user-create/update/delete privileges. Never commit
this credential. Google's official `google-auth-library` JWT client obtains
OAuth tokens through Workers' native `fetch`, supplied through its public
`transporterOptions.fetchImplementation` option. Firebase Admin caches and
refreshes those tokens through its public Credential interface. The default
Node-fetch OAuth transport failed on live Workers responses despite passing
mocked tests; the native-fetch configuration passed actual staging acceptance.
For local development use ignored `.dev.vars`. CI uses generated credentials and
intercepts OAuth locally, so it needs no cloud secrets.

When upgrading an older deployment, follow deployment with migration 0002 and
new acceptance. Dropping the
table removes old stored credentials and prevents rolling back to the old
token-handle implementation without recreating its schema.

`pnpm --filter @mymada/backend test:staging` is an explicit remote test, never a CI
step. Set `FIREBASE_API_KEY`, `FIREBASE_ADMIN_ACCESS_TOKEN` (a short-lived operator
OAuth token with Firebase Auth permissions), and `STAGING_IDENTITY_JOURNAL`
(a private file path outside the repository). It creates exactly two anonymous
users, exercises only synthetic records, disables/revokes those users, and deletes
them in `finally`. The private journal permits cleanup after interruption; it
contains credentials and must not be committed or attached to a PR. No emails
are sent, and existing users are not test targets.

## Tooling decision

Use pnpm + Cloudflare `cf` with its Vite build adapter. `cf` delegates bundling;
the adapter produces deployable Build Output and supports explicit modes.
Oxfmt and Oxlint/tsrs provide the check pipeline; they do not bundle the Worker.
CI uses pinned `pnpm/setup` for pnpm, Node and frozen-lockfile installation,
automatically reading the Node version from the root `.nvmrc`.

- [Cloudflare CLI GA/recommended default, December 8, 2026](https://developers.cloudflare.com/changelog/post/2026-12-08-general-availability/)
- [`cf` build tools, modes and prebuilt deployments](https://developers.cloudflare.com/cf/projects/)
- [Void's Cloudflare integration](https://github.com/voidzero-dev/void/blob/main/docs/integrations/cloudflare.md)
- [`tsrs` installation and compatibility](https://github.com/oxc-project/tsrs)
- [Oxlint type-aware linting and type checking with tsrs](https://oxc.rs/docs/guide/usage/linter/type-aware.html)

Void supports Workers/D1/R2/Durable Objects and adds resource inference and
provisioning conventions. Direct `cf` configuration fits this standalone Syncular
service and its explicit staging resources. This is a fit decision, not a
measured reliability/performance comparison with Void.

Backend-only changes run `.github/workflows/backend.yml`. Android's lightweight
planner and aggregate check remain, but build, lint, JVM and emulator jobs skip.
Mixed changes retain Android selection; edits to the Android selector/workflow
itself still require full Android coverage.
