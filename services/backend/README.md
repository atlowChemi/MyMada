# Backend foundation

Private access-request APIs and offline Syncular replication for the Android volunteer app.

## Local checks

Use Node **26.15.0** and **pnpm 12.28.0** from the repository root:

```sh
pnpm install --frozen-lockfile
pnpm backend:check
pnpm backend:test
pnpm --filter @mymada/backend dev
```

`check` validates migrations, prepares the local analysis schema, then runs Oxfmt
and `oxlint --type-aware --type-check`, with pinned
**tsrs 7.1.0** as Oxlint's type-aware backend. The lint command sets
`TSRS_LINT_RUN_EXTERNAL_CODE=1` so Reylo's configured SQL content mapper runs under Oxlint.
`pnpm --filter @mymada/backend format`
applies formatting. All maintained backend TypeScript (source, tests, scripts and
configuration) is included. `test` builds with **cf 1.0.0**
and runs Node tests against the resulting Worker in Miniflare/workerd, using
isolated D1, R2 and SQLite Durable Objects. Tests generate disposable signing
keys and replace Google's signing-certificate, OAuth and account-lookup responses
only in the test runtime. They never
call Firebase or provision remote resources.

The local Oxlint rule `mymada/no-positional-boolean-defaults` rejects boolean-literal
parameter defaults such as `multiline = false`. Use named options instead:
`{ multiline = false }: { multiline?: boolean } = {}`. Required boolean data
parameters remain allowed; this syntax rule does not infer mode flags or resolve
aliases/expressions used as default values.

## Application migrations

In `packages/db`, Reylo composes the desired application schema from `reylo/schema/*.sql` via
`migrate.schema` in `.reylo.yaml`. Files are grouped by feature (activation, chat,
invitations and users/permissions), with their indexes and triggers alongside
their tables. It generates timestamped SQL files in `reylo/migrations/`.
Commit the affected schema files, migration and
`reylo/reylo.lock` together:

```sh
cd packages/db
pnpm migrations:dev
# Edit the affected files in reylo/schema/.
pnpm migrations:new describe_change
# Review the generated SQL; add any required data backfill.
pnpm migrations:dev
pnpm check
pnpm --filter @mymada/backend test
```

The SQLite database `reylo/development.sqlite` is disposable, for schema authoring
and analysis only. It is not the local D1 application database. `check` also runs
Reylo's migration dry-run, including schema/lock consistency, then prepares the
local database and runs `reylo lint src/queries` for SQL errors and missing indexes.

`migrations/0001_…` through `0012_…` retain their deployed names and contents,
including historical backfills and seed rows. Do not add numbered migrations there.
`reylo/migrations/init.sql` is their schema-only baseline, never a D1 migration.
Do not rename historical files or record a new baseline in production.

Apply both histories **in this order**, using the same D1 history table. For a
disposable local database (a UUID, not a binding name), from `services/backend`:

```sh
db="$(cd ../../packages/db && pwd)"
pnpm exec cf d1 migrations apply "$LOCAL_D1_ID" --local --dir "$db/migrations"
pnpm exec cf d1 migrations apply "$LOCAL_D1_ID" --local --dir "$db/reylo/migrations" --pattern "$db/reylo/migrations/[0-9]*.sql"
```

Production CI uses this same order with `--mode production`. `cf`, not Reylo,
applies D1 SQL and records filenames in `d1_migrations`. Review and test generated
SQL on local D1: the Reylo SQLite shadow alone does not establish D1 compatibility,
and our `cloudflare.config.ts` is not Wrangler's automatic D1-validation config.
Keep the lock's order identical to timestamp filename order; tests enforce this.
After rebasing, regenerate conflicting, unpublished migrations after main's latest
migration rather than reordering or renaming already-deployed history.

Syncular continues to own `sync_*` and the materialized replica tables declared in
`src/schema.ts`; `.reylo.yaml` excludes those objects. Application source tables
and their outbox triggers remain in Reylo. Update the exclusion list when adding a
Syncular-owned table.

### Typed application queries

New application queries live in `packages/db/src/queries/<feature>/*.sql`.
Re-export them from `packages/db/src/queries/<feature>.ts` using relative SQL
paths so Reylo compiles them. Workers import from `@mymada/db/<feature>`.
Use named parameters; nullable comparison parameters need
`::nullable(text)` at each occurrence. Application query migration is incremental.

`migrations:prepare` applies the locked history only to the disposable analysis
database. Check/build/dev/deploy scripts run it before SQL analysis; it does not
apply D1 migrations. After changing branches, use `migrations:dev` to reconcile
that disposable database if its history differs.

Vite loads SQL through `reylo/vite`; Node scripts/tests that import queries directly
or transitively (including `scripts/prepare-ingestion.ts` and the chat importer)
use `node --import reylo/register` (already included in package scripts).
For focused backend tests, prepare/build first, then use:

```sh
pnpm build
node --import reylo/register --test test/dictionary-migration.test.ts test/sync.test.ts
```

Dictionary writes use Reylo's `batch` with bound queries, which calls D1's atomic
batch once. Keep grant/version checks, mutations and receipt completion in that
same batch; separate `.run()` calls would lose the transaction guarantee.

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
The Android Firebase API key must allow `identitytoolkit.googleapis.com` (anonymous
sign-in) and `securetoken.googleapis.com` (token refresh), and Anonymous Auth must
be enabled in the Firebase project. Preserve the key's other restrictions.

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

The server chooses partition `synthetic-v1` for the original synthetic endpoint,
or `access-v1` for `/access/{sync,realtime,segments/...}`, and derives the allowed
`owner_id` from the verified subject. Syncular checks old and new row scopes.
Client identity headers, requested scopes and row IDs do not grant authority.
`private_notes` remains synthetic. Access uses immutable `access_submissions`
and read-only `access_history`; credentials and administrator identities are never replicated.
Each partition's Durable Object serializes D1 sync rounds. R2 holds private
bootstrap segments; it is separate from the public assets bucket.

Syncular 0.112.0 remains protocol-compatible with the standalone Android binding.
Its versioned `D1ServerStorage.ensureSchema`/`migrateSchema` owns internal SQL
migrations; the schema is versioned in `src/schema.ts`. The integration test
applies that migration twice before sending requests. There is no HTTP `/setup`
endpoint. Private APIs use `/api/requests`, `/api/profile`, `/api/devices` and
`/api/admin/{session,codes,permissions}`. Access-request mutations atomically enqueue
sanitized history snapshots through D1 triggers. The partition coordinator publishes
these snapshots through Syncular; its durable reactions apply queued submissions
through the same idempotent validation/uniqueness path as HTTP. Committed sync
reactions and successful API writes wake maintenance immediately. The minute
cron checks the three application outboxes, probes for unfinished reactions and
missing admin revision commits every five minutes, and runs a full sweep hourly
for pruning and reconciliation. External clients cannot publish
history, change an existing submission, or supply its server-owned receipt.
Versioned SQL migrations run before production deployment.

`GET /api/admin/session` checks live grants and returns only the caller's UID and
administrative grants with `Cache-Control: no-store`. No administrative grants
(including a dispatch-only volunteer) returns 403; missing authentication returns 401. This is a login gate, not authorization for subsequent operations: each
privileged endpoint still checks its own live grants.

### Vitals

`GET /api/vitals` is public. It returns `{revision, ranges}` and an ETag; send
`If-None-Match` to reuse a cached snapshot on 304. `ranges` contains `adult`,
`child` and `baby`, each with `pulse`, `breathing`, `systolic` and `diastolic`.
Every metric requires `{low, high}` integers with `0 <= low <= high <= 2147483647`.

`PUT /api/admin/vitals` requires `vitals:write` and the same complete JSON shape,
including the revision the editor opened. Success returns the new `{revision}`;
on 409 reload and review the newer values before resubmitting. The server records
the publisher and time privately. Migration `20261220112815_vitals.sql` grants
`vitals:write` once to active admins holding the same five legacy scopes as the
dictionary backfill below. It audits each addition as `migration:20261220112815-vitals`.
Future publishers require explicit grants; delegation requires the grant itself
and the usual permission management rights.

Revision 1 copies the legacy Firebase values. Updates go to D1 only; older
releases continue reading their existing Firebase reference.

### Dictionary

`GET /api/dictionary/terms` is unauthenticated and returns only published
`id`, `name`, `definition`, `current_revision_id`. Pages contain up to 100 rows;
pass the returned `next` as `after` until null. Pagination is live, not a snapshot.
With `DICTIONARY_KV_ID` configured, only these public pages are cached in KV.
D1 advances the cache generation in the publication or retirement transaction.
Pending suggestion changes reuse existing pages. The 91-day TTL only controls cleanup.
KV misses or failures fall back to D1. Use a separate namespace per environment.

`QUERY /api/dictionary/directory` requires `dictionary:view`. Clients that cannot
send `QUERY` can use `POST` with the same body. Send `{filter, search?, after?}`
in the body to keep queries and term names out of URLs. `all` lists published terms
and pending creations; `creations`, `edits` and `retired` narrow the directory.
The notification inbox uses `pending` for both creations and terms with edits.
Each term appears once, with a pending edit badge even for competing proposals.
Literal substring search includes full names, definitions and pending edits.
`entries` contains up to 50 summaries in SQLite NOCASE name order. Pass `next`
as `after` until null; restart on search or filter changes.

`QUERY /api/dictionary/detail` (same grant and POST fallback) takes `{source,id,after?}`
from a directory row. `entry` contains the full term or proposed creation, including
its reviewed version and the caller's own pending proposal ID if present. `items`
lists competing edits. Use `source:"history"` with a term ID for newest-first
revisions instead. Pass `next` as `after` for subsequent 15-item pages.

Term and creation details include `ai_review` (null until available), with
`recommendation` (`keep`, `draft` or `review`), nullable `draft` (`name`,
`definition`) and `reason`, `disagreement`, `suspicious` and `evaluated_at`
(Unix milliseconds). Creations cannot recommend `keep`. These results can be
wrong: disclose AI use and require a human decision. Opening details never runs AI.
Creations also include `duplicate_check`: null for unavailable or stale results,
otherwise `{complete,matches}`. Each match includes `id`, `current_revision_id`,
`name`, `definition`, `exact` (normalized name) and `relation` (`same`, `related`,
`uncertain` or `unchecked`). Exact matches may precede the verdict. An incomplete
check cannot rule out duplicates.

Authenticated `/api/dictionary/pending[?term_id=…]` returns only the caller's
pending proposals (100-row `after`/`next` pagination). Reopen those whole-term
values when present. `POST /api/dictionary/commands` accepts:

- Save: `{id, kind:"save", term_id:null|string, suggestion_id:null|UUID, name, definition}`.
  `id` is a fresh UUIDv4 per save. Existing-term saves replace the one pending
  proposal for that owner/term; pass its `suggestion_id` when editing it so a
  moderation race returns `suggestion_conflict` instead of starting a new proposal.
  New-term names are not unique; independent saves without a suggestion ID create
  independent proposals. No user-editor base revision is required.
- Publish edited text: `{id, kind:"publish", term_id, current_revision_id, name,
  definition, suggestion_id?, suggestion_version?}`. Send null term and explicit
  null revision for a creation, or the published term ID and reviewed revision
  for an edit. When resolving a proposal, send both its ID and reviewed version.
  The original proposal stays intact and is marked approved; the revision records
  the administrator's wording. Without a proposal, publish directly. All other
  pending edits on the term are superseded. This requires both moderation grants,
  uses one command receipt and never saves an intermediate proposal.
- Approve: `{id, kind:"approve", suggestion_id, suggestion_version, current_revision_id}`.
  Copy **both** reviewed versions from `/api/dictionary/review` or `/api/dictionary/detail`; explicit null
  `current_revision_id` is required for a new term. The backend atomically checks
  both, creates an immutable whole-term snapshot, updates publication, approves
  the selection and rejects every other pending proposal for that term as
  `superseded`, with the same resolution revision and server decision actor/time.
- Reject: `{id, kind:"reject", suggestion_id, suggestion_version}`. Records actor/time
  and reason `rejected`, with no publication or resolution revision.
- Retire: `{id, kind:"retire", term_id, current_revision_id}`. Requires both
  moderation grants and the exact published revision. Removes the term from public
  pages and queues its replica deletion, rejects pending edits, and retains the
  decision and revisions. `/api/dictionary/retired` requires `dictionary:view`
  and returns `terms` with `retired_at` (50-row `after`/`next` pages).

Once any term is retired, roll back only to a Worker that filters retired terms
from public pages and sync projections. Older readers expose retained snapshots.

`dictionary:view` permits `/review` and `/revisions/:term` (50-row `after`/`next`
pages). Decisions require both `dictionary:view` and `dictionary:approve`, checked
inside the mutation transaction. `20261219205438_dictionary.sql` backfills these two grants once for
existing active administrators holding all five legacy bootstrap scopes:
`codes:view`, `codes:approve`, `admin_permissions:view`, `admin_permissions:add`,
`admin_permissions:delete` (the same criterion used by the chat migration).
It preserves other grants, records before/after permission audits with actor
`migration:0013-dictionary`, and updates only affected permission revisions.
Recorded backfills cannot restore later revocations. Future users and administrator
provisioning require explicit dictionary permission selection.

Command receipts are `{id,result,suggestion_id,revision_id}`. HTTP 200 means a
receipt, not necessarily acceptance: inspect `result` (`accepted`, `forbidden`,
`rate_limited`, `term_not_found`, `suggestion_conflict`, `revision_conflict`).
Retry identical commands with the same ID; changed payload/actor returns 409.
Business rejections are permanent receipts too: rereview/correct and use a new ID.
Names are trimmed nonempty text up to 200 UTF-16 units; definitions up to 4000
(multiline allowed). Unknown fields, control characters and invalid types are
rejected; HTTP bodies are capped at 8 KiB. Commands are limited to 30 per UID/minute.

Schema v6 adds `/dictionary/{sync,realtime,segments/...}` in partition
`dictionary-v1`; v2/v3/v4/v5 remain served unchanged. The existing schema generator
can emit v6 when a native client adopts it. `dictionary_commands` carries the same
command fields plus authenticated `owner_id` and a server-owned JSON `result`
receipt. Immutable queued commands run through the HTTP command authority.
Read-only `dictionary_pending_rows` uses the private owner scope and removes
decided rows; `dictionary_term_rows` uses `public_scope:"published"`. That sync
transport requires silent authentication; unauthenticated readers use `/terms`.
The outbox republishes current authority on POST/cron and cannot resurrect old
pending snapshots. Clients must finish paginated bootstrap before treating a pull
as complete; v6 has six owner-scoped tables.

Historical published snapshots may have null `approved_by`; new approvals cannot.
Legacy pending proposals require manual selection before any future import.

### Legacy dictionary preparation

`scripts/prepare-dictionary-ingestion.ts` reads a private, collection-scoped Firestore
REST export shaped as `{project,readTime,pages:[{documents:[...]}]}`. Preserve that
original export; do not export unrelated collections. Its directory must be 0700
and source/output files 0600, outside the repository.

```sh
node --import reylo/register scripts/prepare-dictionary-ingestion.ts \
  --input /private/dictionary/firestore-dictionary.json --project PROJECT_ID \
  --out /private/dictionary/plan-directory
```

The output directory must already exist and be empty. The CLI writes `review.json`,
human-readable `review.md`, and `plan.json` with exclusive creation. It prints only
aggregate counts and source/plan hashes; it has no remote-apply or Firebase-write path.
Malformed/unrecognized fields block plan generation but leave private review material.
Firestore document IDs are authoritative; embedded `key` mismatches are reported.
Published text is validated but preserved byte-for-byte, including surrounding
whitespace. Pending `newName`/`newDefinition` overlay the published values into one
whole-term proposal; pending new terms remain independent.

By default the plan imports **published entries only**. After manual review, an
optional private `--selection` JSON contains `{sourceSha256,reviewedBy,accepted}`.
`accepted` is an explicit array of `{id,proposalHash}` copied from the review.
Missing IDs are excluded, not approved or deleted. Unknown/duplicate/stale selections
fail. Generate each plan in a fresh private output directory. No proposer UID is
invented for legacy data.

`applyDictionaryIngestion(db, plan, expectedSha256)` is the narrowly scoped apply
entry point for a separately authorized D1 operation; it checks the independently
reviewed hash of `JSON.stringify(plan)` and uses Reylo's single atomic D1 batch.
The CLI itself only prepares files. The immutable initial revision is its import
receipt: repeating the same source is a no-op, different published values or
colliding target IDs fail atomically. Later live publication is never rolled back.
Selected legacy proposals require the recorded reviewer's live dictionary view/approve
grants in that batch. An edit selected after intervening live publication fails.
Initial snapshots have null historical approver and origin suggestion; selected
legacy snapshots record the reviewing admin but retain null originating suggestion
because the legacy source has no authenticated proposer. The private source/selection
manifest is the provenance record. Initial `published_at` is the export snapshot time,
and selected revisions use preparation time; neither claims a historical publication
timestamp. Import triggers enqueue the existing Syncular outbox.

Rehearse against disposable Miniflare D1 using both migration histories before
requesting production application. `test/dictionary-ingestion.test.ts` exercises the
same apply function, concurrency, rollback, content conflicts and live-edit protection.
Data import needs no schema change or new migration.

### Notification incident access

`alert:view` alone qualifies an active user for the Admin session. It grants no
recovery authority. The [Alerts runbook](../alerts/README.md) covers first access
and rollout. Delegation and invitation use the usual possession checks. Removing
this grant through `PUT /api/admin/permissions/:uid` requires the reviewed
`revision` and `revoke_alert_view: true` together with the replacement permission
list. `alert:resolve` additionally requires `alert:view`. Removing recovery access
requires the reviewed `revision` and `revoke_alert_resolve: true`; supply both
flags when removing both grants. An omission without confirmation returns 409;
reload with a current editor.

`GET /api/admin/alerts/*` requires a live `alert:view` grant. Responses are
`no-store`. Refresh on entry, notification or explicit request; do not poll.

- `incidents?filter=open` (default) sorts by last occurrence, newest first.
  `filter=closed` includes resolved and dismissed incidents by closure time.
  `incidents/:id` returns the incident and latest recorded occurrence category
  and attempt count. A push group reference is not an incident ID.
- `reports` returns newest first, with severity and the exclusive UTC end of
  each 48-hour window. Both lists return up to 25 entries. Pass `next` as
  `after` with the same filter until null. Pages are live: refresh from the
  top for new incidents, recurrences that move up or changes of state.
- `status` returns the outstanding count, latest report, whether the most
  recently completed window lacks a snapshot, next UTC boundary and observed
  channel health. An absent channel has no recorded outcome. Snapshot creation
  and channel acceptance are separate; neither proves device or inbox delivery.

`POST /api/admin/alerts/incidents/:id/close` requires `alert:view` and
`alert:resolve`. After human confirmation send `confirmed: true`, a new UUIDv4
`command_id`, the reviewed `occurrences` count as `version`, and one pair:

- `action: resolve` with `reason: recovered` or `handled_manually`
- `action: dismiss` with `reason: duplicate` or `no_action_needed`

On a lost response repeat the exact command as the same actor. On 409 reload
the incident and review it again. A successful closure records the actor UID
internally and the transition from open to resolved or dismissed. Detail exposes
the reason, action, time, version and `by_me` without returning the UID. The
receipt expires with the incident during 30-day cleanup. Closure neither retries
nor cancels the original job. A subsequent failure can open a new incident.

### Admin invitations

`GET /api/admin/users` is the unified, view-gated Users feed. It accepts `filter`
(`all` by default, `users`, `pending`, `accepted`, `expired`, `revoked`) and an opaque
`after` cursor. Pages contain at most 50 entries ordered by stable internal user ID
and invitation ID. All contains one entry per active admin or pending user (latest
invitation); invitation-state filters expose linked history. Accepted is historical,
not evidence of current admin authority; `users` contains current admin grants.
Pagination is live, not a cross-request snapshot: pull to refresh changes or new rows
behind the cursor. Refresh expired cursors on HTTP 409 and at `nextExpiry` relative to
`asOf`. There are no global invalidation counters. `GET /api/admin/invitations/:id`
returns current detail and actor grants without secrets.

Migration `0012_pending_users.sql` adds stable internal `users.id`, nullable UNIQUE
`firebase_uid`, and pending/active state. Existing public UID, permission, device,
chat, audit and Syncular ownership contracts remain Firebase UIDs. Pending users
have no UID or active grants; default chat access requires active state. Invitations
retain tokens, delivery and offered grants and reference the internal user ID.
Concurrent invites share one pending row per conservatively normalized email.
Acceptance either activates that row or reconciles it into the existing UID's account,
relinks its invitations and records `user_identity_audit` in the grant/consume
transaction. Existing profiles, permissions and ownership are preserved. Contact
`users.email` never proves identity or causes a merge; the token plus verified Google
email and live Firebase account checks are still required.

`/api/admin/invitations` lists 50-row UID-independent invitation pages for
`admin_permissions:view`. Creation requires that grant plus `admin_permissions:invite`
and possession of every selected admin grant. The client supplies a UUID operation
ID, email and permissions; repeating the same creation is idempotent. No recipient
Firebase account lookup or creation happens at invitation time. Email normalization
trims surrounding whitespace and lowercases the domain only; local-part case, dots
and plus tags remain distinct. This conservative comparison may require a corrected
invitation when the entered local-part spelling differs from Google's verified email.

Invitations last 72 hours. The original inviter can resend up to three times,
at least 60 seconds apart, using a new UUID operation ID. Resend rotates the
256-bit token, invalidates the old link and renews expiry; it waits out any active
delivery lease. Revoke requires view/invite/delete authority and prevents acceptance,
but cannot recall mail already handed to the provider. Only a token hash is stored
in invitation records. Frozen mail bytes are AES-GCM encrypted in `invitation_emails`,
using the existing activation key and delivery worker. Provider retries reuse the
same key/bytes within the existing 23-hour retry window; explicit resend uses a new
key. Token material stays in the URL fragment and POST body, never list responses.

`POST /api/admin/invitations/:id/accept` accepts `{token}` from an authenticated
Google/Firebase identity **without requiring prior admin access**. Google sign-in
can create that identity. Both verified token email and the live account email
must match; the inviter must still be enabled, not token-revoked since invitation
issuance, and hold view/invite and all offered permissions. The invite grant is
independent of add (editing existing accounts) and requires view as a prerequisite.
The existing permission editor can delegate it only when the actor also holds it.
Grant checks, single-use
consumption, preserving existing grants and permission auditing commit atomically.
Self-acceptance is forbidden. Expired/revoked/mismatched/replayed links give a generic
unavailable response without disclosing recipient records. Admin session and all
other endpoint authorization remain mandatory.

Operator setup (separate from code merge):

- Apply migration `0011_admin_invitations.sql` through the normal backend deployment. The catalog
  change preserves existing grants; the bootstrap migration adds invite authority
  only to the three verified legacy UIDs, retaining the view prerequisite and
  recording before/after permission audits with a migration actor. It does not
  create missing identities, restore removed viewing rights, or grant future admins
  automatically. Verify three `migration:0011-admin-invite` audit receipts after
  the approved production deployment; missing prerequisites/accounts require operator
  review rather than a broad fallback. Replaying the seed cannot restore a later
  revoked grant or overwrite later permission revisions.
- Configure `ADMIN_INVITATION_LINK_URL=https://<backend-host>/admin-invite`, existing
  `ACTIVATION_KEY` and the same invitation link on Notifications.
- Configure `ADMIN_APP_SHA256_CERT_FINGERPRINTS` with comma-separated approved
  SHA-256 signing fingerprints for `atlow.mymadaadmin`. Do not substitute a debug
  signer for the distributed app. The asset-links endpoint retains MyMada's signer.
- Distribute the approved admin app independently and configure its Firebase
  Google provider/OAuth signing credentials and backend host. Without the app, the
  landing page only explains installation and reopening the original email link;
  it neither redeems invitations nor implements deferred installation/deep links.
  Verify installed-app routing and new-account sign-in on authorized accounts before
  claiming end-to-end onboarding acceptance.

### Admin request history

`GET /api/admin/codes?filter=pending` requires `codes:view` and returns at most 50
rows plus `next`, `revision`, `asOf` and `nextExpiry`. Filters are `all`, `pending`
(default), `approved`, `rejected`, `expired` and `activated`. Activated is derived
first; only unactivated approvals expire. Imported requests remain rejected and
unknown timestamps remain null. Ordering is immutable `(COALESCE(created_at,0), id)`
descending. Pass `next` unchanged as the URL-encoded `after` parameter with the same
filter. Expiry is evaluated at the cursor's fixed `asOf`; cursors expire after one
hour. Any intervening request insert/update/delete returns 409 `stale_cursor`,
requiring a first-page refresh rather than silently skipping or duplicating rows.
`GET /api/admin/codes/:id` returns safe details and current `canApprove`; the existing
`POST /api/admin/codes/:id/review` independently enforces live `codes:approve`.
Both responses include `reviewer_name` from the selected reviewer's stored profile,
or null when absent. It is a display label, not authorization evidence; no profile
email or administrator directory is exposed.
Neither endpoint exposes credentials or raw legacy records. Responses are no-store.

The pinned Syncular scope subscription is not a filtered, bounded history query.
The admin therefore downloads HTTP pages on demand and subscribes through
`/admin-requests` to partition `admin-requests-v1`, scope `admin_scope=requests`.
Only a singleton `admin_request_revision` is replicated, with no requester PII.
Live `codes:view` grants govern this scope, including socket scope refresh; clients
cannot write the signal. SQL migration 0008 increments a durable generation in the
same transaction as request changes; write maintenance and the recovery sweep
publish it. The Android screen syncs on start and realtime wakes, with a
five-minute fallback and a 30-second retry after failure,
refreshes its first page on a changed revision or earliest approval expiry, and
closes its replica on stop. This trades scroll-position retention during mutations
for consistent bounded pagination. It is not full-history offline synchronization.
Volunteer `access-v1` subscriptions remain owner-only.
The server retains schema versions 2 (access) and 3 (chat) in its supported schema
window so existing installations continue to sync when version 4 adds the admin signal.

`PUT /api/devices/:id` accepts `{token, app}`. `app` is `mymada` (the default for
existing registrations and older clients) or `admin`. It selects a notification
destination, never grants permissions. The endpoint supports multiple installations per UID and rejects ownership
or token collisions. Account switching must finish the old owner's
`DELETE /api/devices/:id` before registering the same installation/token for the
new owner. An offline client must preserve pending cleanup; rotating an FCM token
does not transfer ownership. Deletion affects only the caller's specified device.

### MyMada phone recovery

Deploy the `installation_recovery` migration and Worker before distributing the
client. `PUT /api/devices/:id/recovery` registers a random 32-byte secret for
an authenticated anonymous or previously recovered owner, independently of FCM.
D1 stores its SHA-256 verifier, source authentication time and one-year expiry.
The app renews it after 90 days of elapsed time when used. A backup is reusable
by multiple phones until expiry or revocation. Never log the secret or tokens.

`POST /api/recovery` takes only that bearer credential. It checks the active
owner, grants, provider links, Firebase disablement and token revocation before
issuing a Firebase custom sign-in token for the stored UID. It cannot recover
Admin accounts. Revoke Firebase refresh tokens to invalidate earlier credentials
for an owner; removing one verifier prevents future restores from that backup
but does not sign out an already recovered phone.

## Private dispatch configuration

`GET /api/dispatch/configuration` uses `requireGrant` for `dispatch:read` in
`user_permissions`, granted by redeemed activation or automatic volunteer detection.
This grants no administrator management permissions.
Approval awaiting redemption does not grant access. The
endpoint reads `dispatch-v1.json` from the private
`mymada-backend-<mode>-dispatch-config` R2 bucket (`DISPATCH_CONFIG` binding).
Keep public bucket access disabled. The source of truth is
[`protected-assets/dispatch-v1.json`](../../protected-assets/dispatch-v1.json).
Edit it through a PR; the Assets workflow (`.github/workflows/assets.yml`)
validates it with the same validator as the endpoint. On master, it uploads the
file and verifies the downloaded bytes in a serialized asset-publication job
using `r2-production` credentials, independently of backend deployment.
Same-repository PRs use `r2-preview` credentials for a read-only rclone dry run;
forks receive validation only. Both environments need the existing
`R2_ACCESS_KEY_ID` and `R2_SECRET_ACCESS_KEY` secrets scoped to the dispatch bucket:
read-only for preview, read/write for production.
Schema changes must remain compatible with deployed consumers; coordinate API
changes separately from asset publication. An unsupported file returns 503.

The file is at most 8 KiB: `{ "version": 1, "phones": { "jerusalem": "...", ... } }`,
with exactly the 12 stable region keys in `src/dispatch-config.ts`, each holding
an E.164 phone string. Property order does not matter. No other keys are accepted.
The configuration is intentionally versioned in this public repository; private
R2/API access does not make its source contents secret. Never put credentials here.
Missing or invalid objects return 503. Successful responses include an ETag;
`If-None-Match` returns 304 only after authentication, authorization and validation.
Clients retain their last valid private offline copy when refreshing fails.

`POST /api/dispatch/access` accepts `{ "volunteer": true }` from an authenticated
installation and idempotently grants `dispatch:read`. Fresh installations detected
as volunteers and existing unlocked installations use the same background flow,
without approval or reapplication. Eligibility is client-reported: a modified
client can make the same assertion. This does not create redeemed activation history.
Grants remain scoped to the authenticated UID. Redemption grants the same permission
atomically; the migration backfills previously redeemed installations.

## Private chat contract

Chat uses `/chat/{sync,realtime,segments/...}` (partition `chat-v1`), with
`chat_commands` scoped to the authenticated `owner_id`, and read-only
`chat_room_rows` / `chat_message_rows` scoped by `room_id`. The native adapter
optimistically displays pending `send` commands alongside accepted message rows,
deduplicating by command/message UUID. A queued command is not acceptance.
On receipt, remove its optimistic display; show rejected operations as errors.
Command receipts clear their text/name/legacy identifier after processing.
The reviewed Syncular schema window serves versions 4, 3 and 2, so existing access
replicas continue to work during the backend-first rollout. Regenerate the native
schema asset when integrating chat/version 3.

`QUERY /api/admin/chats` searches visible conversations by name or message
using a JSON `{search}` body. Clients that cannot set `QUERY` may use `POST`
with the same body. Both require `chat:view_all` and return non-cacheable results.
Use `GET` for the unsearched list.

`POST /api/chat/commands` is the equivalent authenticated admin/HTTP contract:
`{id: UUID, kind, ...}`. Allowed kinds/fields:

| Kind     | Additional fields                     | Permission      |
| -------- | ------------------------------------- | --------------- |
| `open`   | none                                  | `chat:view`     |
| `name`   | `name` (1–200 characters)             | `chat:view`     |
| `send`   | `text` (1–4000 characters, multiline) | `chat:view`     |
| `claim`  | `legacy_id`                           | `chat:view`     |
| `reply`  | `room_id`, `text`                     | `chat:reply`    |
| `delete` | `room_id`                             | `chat:delete`   |
| `seen`   | `room_id`                             | `chat:view_all` |

Success returns `{id,result,room_id}`. `result=accepted` means the authoritative
mutation committed; `forbidden`, `rate_limited`, `room_not_found`,
`claim_unavailable` and sync-only `invalid` are terminal receipts. Retry the same
UUID and identical input after an ambiguous response; reusing an ID with another
actor/input returns HTTP 409. New attempts after a terminal rejection use a new
UUID. No actor, administrator UID, timestamp or status is accepted from clients.
Each Firebase UID has one room, shared by its recovered installations and
independent of their notification registrations.
There are at most 30 new commands per UID/minute, including rejected commands.

`GET /api/chat/room` returns the caller's room or null; `GET /api/chat/rooms`
requires `chat:view_all`, returns `{rooms,next}` (50 rows, `?after=<last id>`).
`GET /api/chat/rooms/:id/messages` requires own-room `chat:view` or
`chat:view_all`, returns `{messages,next}` (50 rows). Encode the returned
`{sent_at,id}` cursor as JSON in `?after=`; ordering is timestamp then ID, with
unknown historical timestamps first. Deleted messages are excluded.

Every newly recorded installation initially receives only `chat:view`.
Migration 0007 adds the three new admin scopes **once** to existing users holding
the five scopes granted by the verified legacy-admin ingestion policy
(`codes:view`, `codes:approve`, and all three `admin_permissions:*` scopes).
`dispatch:read` and partial delegated scopes are not admin evidence.
There is no continuing admin-default trigger. Revocations stay revoked.
The offline ingestion CLI now requires explicit comma-separated `--admin-scopes`;
permission-management APIs likewise require an explicit list.

`delete` soft-deletes all messages currently in a room, with deleting UID/time.
The sync publisher emits actual row deletes (including scope-move deletes on
claims), not empty upserts. Cron physically removes authority rows after 30 days
and prunes completed reactions and the Syncular log using its retention/horizon
API, without retaining a minimum number of old commits. Reconnecting replicas
behind that horizon must bootstrap. Permanent ID/hash receipts prevent old
commands or a repeat import from recreating purged messages.
**The production deploy command reconciles the private SEGMENTS bucket's lifecycle expiration
for two days**, above Syncular's 24-hour segment TTL. Expiry denies old segment
downloads but does not itself physically remove R2 cache objects; lifecycle GC
is required for complete physical retention. Operator backups have their own
retention policy. No lifecycle settings are changed by local tests.

`pnpm --filter @mymada/backend deploy:production` reconciles retention before
deploying the Worker, including manual deployments through that command. The pinned
`cf` R2 binding has no lifecycle configuration option, so
`node scripts/segment-retention.ts --mode staging` (from this directory; also accepts
`production`) uses the Cloudflare REST API with `CLOUDFLARE_API_TOKEN`. The account
and SEGMENTS bucket come from the same per-mode config as the Worker; the token
needs lifecycle read/write (`Workers R2 Storage Write`) on that bucket.

Only the three `syncular-cache-{seg,rec,find}-expire-2-days` rules are managed:
`seg/`, `rec/`, and `find/` expire after 172800 seconds; `stats/` is not targeted.
Other rules/fields, including multipart cleanup, are preserved. Matching policies
cause no update. Invalid policies, overlapping expiration rules, owned-ID prefix
conflicts, API errors, concurrent changes detected on reread, or readback mismatch
stop deployment. There is no automatic write retry; rerunning starts with a read.
CI runs under its existing production lock. The lifecycle API has no conditional
PUT: serialize operator edits with deployments to avoid the remaining read/write
race. Unrelated pushes that skip deployment do not reconcile drift; manual workflow
dispatch forces the backend checks/deployment.

Physical deletion is asynchronous (typically within 24 hours after expiration,
sometimes longer), including previously uploaded cache objects; this is not a
strict 48-hour erasure guarantee.

Replies atomically enqueue one notification per registered MyMada device.
Incoming installation messages enqueue a generic `admin_chat` event only for
Admin devices of active users with `chat:view_all`. Delivery rechecks the app,
grant and unread state; the admin hint carries no room or message identifiers.
The chat outbox publishes unattempted device references for each message during
sync, including socket sends. Notifications uses delayed queue messages for retries
and rechecks the latest token on each of up to ten leased attempts.
`chat_notifications` records attempts, outcome and completion.
The MyMada FCM hint contains room/message IDs and generic text, never message content.
Clients deduplicate on `message_id` and sync the authoritative conversation.
FCM has no exactly-once send key: an ambiguous provider response can produce a
duplicate hint. Explicit `UNREGISTERED` removes only the still-matching token.
FCM acceptance is not phone delivery.

### Offline legacy chat preparation

`node --import reylo/register scripts/prepare-chat-ingestion.ts --input /private/chats.json --out /private/plan.json`
prepares a private parameterized SQL plan; it has no network or remote-apply path.
Input is the exported `chats` object, not a full Firebase root. Execute all plan
statements in one transaction only after separately authorized source review and
backup/reconciliation. Repeated identical imports are no-ops, including after a
claim/purge; conflicting source content fails closed. The planner rejects unknown
fields or timestamp formats rather than silently discarding them.

The retained Android `Settings.chatIdentity`, falling back to `Settings.fcm`,
matches Firebase `chats/{identifier}`. Rooms preserve `Name`, `LastSent`,
`SeenByAdmin`; messages preserve `sender`, `msg`, optional millisecond `time`,
and `WhatsApp`. The retired `WhatsApp` flag is discarded; message text is preserved
as ordinary chat history. Name-only rooms are valid. Missing times remain null.
Sender equal to the legacy identifier means historical installation author;
otherwise only literal `admin` is accepted, as historical administrator with NULL UID.
Unexpected senders fail preparation. Original sender text remains in `legacy_sender`.
New replies always carry the authenticated administrator's actual UID.
The chat wire columns remain unchanged with string `sender_kind` (`installation` or `admin`)
and nullable `sender_uid`; clients must support historical admins without a UID.

Forward migration 0009 reclassifies only the retired sender kind whose original
sender is `admin`, preserving all message fields, deletion state and import receipts.
Any other retired-kind row aborts the migration transaction for source review.
Corrected rows enter the sync outbox; existing replicas converge when it drains.
Import receipts hash the accepted source values so identical reimports remain
no-ops even after claims or purges; changed source content fails closed.

Authenticated `claim` is a one-time, first-claimant migration exception approved
in #244: possession of a previously exposed identifier is **not** ownership proof.
The claimant atomically moves that history into its own room; competing claimants
and a second successful claim by the same UID are refused. The retained key is
SHA-256 indexed in D1; Firebase client chat access remains denied.
No production import or Firebase rule change is part of this code.

## Native offline consumers

`src/schema.ts` is the wire schema. After changing it, run
`pnpm --filter @mymada/backend exec node --import reylo/register scripts/client-schema.ts --write`;
`backend:check` verifies the Android asset against its explicitly supported
schema version; an unsupported version or mismatched shape fails. `--write`
always emits the newest schema. Remove an older schema window only after its
clients have migrated.

The reusable Android `AppSync` runtime owns per-identity replicas, Firebase header
refresh, foreground sockets, reconnect retries and a network-constrained persisted
JobScheduler job. Register a feature's `ReplicaSpec`, then implement its row decoding
and mutations in a feature adapter. `SyncReplica` owns the native client/event pump.
Chat and dictionary can reuse these layers; each still needs its own schema,
server authorization and conflict rules.

First-time anonymous identity creation requires connectivity. Once established,
submissions commit to the native SQLite outbox and history reads from the local
replica, including after process restart. “Queued” is not server acceptance.
Approval and credential redemption remain server-authoritative; offline rows
cannot approve a request. Background retries follow Android's scheduling limits.

For native wire acceptance, install the app/test APKs on an owned isolated emulator,
allow guest loopback only, and run `NATIVE_SYNC_SERIAL=emulator-PORT ADB=/path/to/adb
pnpm backend:test`. The optional test uses adb reverse to the built Worker's
ephemeral Miniflare fixture, mocked Firebase and disposable local D1—not production.

## Configuration and acceptance boundary

`development`, `staging` and `production` have separate Worker/database/bucket
names derived from the mode. Development runs locally; `pnpm backend:build`
and tests explicitly use development. Configuration without a mode also defaults
to development. Remote builds/deployments explicitly select `--mode staging` or
`--mode production`.

Copy `.env.example` to the ignored `.env.<mode>` file for local use. Vite loads
those settings, with process environment variables taking precedence. Remote
environments require `CLOUDFLARE_ACCOUNT_ID`, `FIREBASE_PROJECT_ID` and
`BACKEND_D1_ID`; configuration contains no account/project/database IDs.
Development uses local D1 and defaults to the non-live `demo-mymada` project.
Set a real project and the runtime secret in `.dev.vars` to use live Auth locally.
Approvals require `ACTIVATION_KEY` (32 random bytes, base64 encoded), supplied as
an environment secret at deploy time and a runtime secret locally. Without it,
approvals return 503. Keep this key stable: it protects queued activation material.
Approvals also require an HTTPS `ACTIVATION_LINK_URL`.
The latter defaults to `${BACKEND_URL}/activate` (a non-live placeholder locally).
On Notifications use a sending-only Resend key restricted to `mymada.atlow.dev`; disable click/open
tracking for this domain. The sender is `MyMada <noreply@mymada.atlow.dev>`.
The compatibility date and entrypoint remain versioned code/runtime choices.

### Activation delivery

`POST /api/requests/:id/redeem` accepts exactly one of `{code}` or `{token}` from
the authenticated owning installation. Five failed guesses lock manual-code
redemption; the high-entropy link remains usable. Activation and credential
consumption commit atomically, once, before the original 72-hour expiry.
After a lost response, fetch the request to learn its permanent activation state.

`POST /api/requests/:id/resend` accepts a fresh UUID `{id}` for an idempotent resend.
Up to three resends are allowed, at least one minute apart, after provider acceptance
or exhaustion of the automatic retry window. Retries of the same UUID do not enqueue
again. Resends preserve both credential expiry and the failed-attempt counter.

Approvals, invitations and explicit resends publish email references after their
D1 transaction commits. Notifications claims and sends them. Activation email
acceptance atomically creates per-device push intents and immediately queues
the new references. The consumer schedules transient retries with delayed queue
messages after saving the due time. The backend's hourly recovery sweep republishes
up to 100 due references per category (activation email, invitation email, activation
push and chat push) and closes expired retry windows. A missed handoff may wait
until that sweep, or longer if there is a backlog.
Database leases recover interrupted work. Email retries preserve the encrypted
message bytes and provider idempotency key; automatic retries stop after 23 hours,
before Resend's 24-hour deduplication window ends. Inspect `activation_emails`
delivery timestamps, attempt counts and sanitized `last_error` for failures.
Provider acceptance is not inbox-delivery confirmation. Invalid payload responses
(400/422) stop automatic sending until the retry window ends; fix the underlying
configuration before requesting another send.

FCM is queued per registered installation only after Resend accepts the email.
It carries a status hint, never activation credentials or authorization. Transient
failures retry up to ten times; an ambiguous FCM response can produce a duplicate
hint. Only explicit `UNREGISTERED` responses remove tokens, conditionally on the
token still matching. Notifications requires `cloudmessaging.messages.create`;
the backend needs `firebaseauth.users.get`.

Inspect `activation_notifications.outcome` to distinguish `accepted` (FCM accepted
the request, not proof of phone delivery), `device_missing`, `unregistered_removed`,
`unregistered_preserved` (the conditional deletion preserved a changed registration),
and `retryable_failure`. `completed_at` means processing is terminal, not that a
notification arrived. Historical rows retain a NULL outcome because their original
result cannot be inferred. The outcome stores the latest attempt; retry limits and
expiry still apply to `retryable_failure`. Each saved attempt also emits an
`activation_fcm_outcome` JSON log with attempt, outcome,
HTTP status and sanitized error category. Provider bodies, FCM tokens and activation
secrets are excluded. `cloudflare.config.ts` enables persisted invocation/application
logs, traces and Issues, with 100% sampling and query-string redaction. Keep these
settings in deployment configuration so dashboard changes survive deployments.

Links carry request ID and token in the URL fragment. `GET /activate` is an inert,
non-cacheable fallback: browsers and email scanners cannot redeem. Android App Link
association is served at `/.well-known/assetlinks.json` for `atlow.chemi.mymada`
and the maintainer-supplied Play app-signing fingerprint. Debug keys are excluded.
Keep the Android `backendUrl` origin aligned with the link origin; a custom link
host must serve the same association. Backend deployment alone is not verified
Android App Link acceptance.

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

The CLI loads deployment settings from `.env.staging` or process environment variables.

Provision and verify [Notifications](../notifications/README.md) before deploying
the backend. Each environment publishes references to `mymada-notifications-<mode>`.
Use the same D1 database and activation key in both Workers.

```sh
pnpm --filter @mymada/backend exec cf deploy --mode staging --secrets-file /private/path/staging-secrets.json
```

After upgrading an existing staging backend, remove any retained `RESEND_API_KEY`
from that Worker only. The Notifications Worker still needs its own binding.

The SDK version requires `FIREBASE_SERVICE_ACCOUNT`, a JSON-string secret with
the service account's `project_id`, `client_email` and `private_key`. Use a
dedicated account for Firebase Auth user reads (`firebaseauth.users.get`);
the deployed Worker needs no user-create/update/delete privileges. Never commit
this credential. Google's official `google-auth-library` JWT client obtains
OAuth tokens through Workers' native `fetch`, supplied through its public
`transporterOptions.fetchImplementation` option. Firebase Admin caches and
refreshes those tokens through its public Credential interface. The default
Node-fetch OAuth transport failed on live Workers responses despite passing
mocked tests; the native-fetch configuration passed actual staging acceptance.
For local development use ignored `.dev.vars`. CI uses generated credentials and
intercepts OAuth locally, so it needs no cloud secrets.

`pnpm --filter @mymada/backend test:staging` is an explicit remote test, never a CI
step. It loads `.env.staging` if present. Set `BACKEND_URL`, `FIREBASE_PROJECT_ID`,
`FIREBASE_API_KEY`, `FIREBASE_ADMIN_ACCESS_TOKEN` (a short-lived operator
OAuth token with Firebase Auth permissions), and `STAGING_IDENTITY_JOURNAL`
(a private file path outside the repository). It creates exactly two anonymous
users, exercises only synthetic records, disables/revokes those users, and deletes
them in `finally`. The private journal permits cleanup after interruption; it
contains credentials and must not be committed or attached to a PR. No emails
are sent, and existing users are not test targets.

## Production deployment on merge

On each push to `master`, Backend and Dictionary AI independently select
unfinished work, run checks and deploy their own Worker when needed. PR runs
only check the code. Each workflow has its own deployment lock and can be
retried by manual dispatch on `master`.

The `backend-production` GitHub environment allows only `master`, with no manual
approval gate. It supplies these settings:

| Type     | Name                       | Purpose                                                                        |
| -------- | -------------------------- | ------------------------------------------------------------------------------ |
| Variable | `CLOUDFLARE_ACCOUNT_ID`    | Target Cloudflare account                                                      |
| Variable | `BACKEND_D1_ID`            | Production database UUID                                                       |
| Variable | `DICTIONARY_KV_ID`         | Optional KV namespace ID for published dictionary pages                        |
| Variable | `ENABLE_DICTIONARY_AI`     | Defaults to `true` in production CI; set `false` and redeploy to pause reviews |
| Variable | `FIREBASE_PROJECT_ID`      | Firebase identity project                                                      |
| Variable | `BACKEND_URL`              | Production endpoint for the post-deploy check                                  |
| Secret   | `CLOUDFLARE_API_TOKEN`     | Account-scoped Workers Scripts, Queues, D1 and R2 edit; Account Settings read  |
| Secret   | `FIREBASE_SERVICE_ACCOUNT` | Dedicated production Auth-reader credential                                    |
| Secret   | `ACTIVATION_KEY`           | Stable base64-encoded 32-byte activation encryption/HMAC key                   |
| Variable | `ACTIVATION_LINK_URL`      | Optional HTTPS activation link override; defaults to backend `/activate`       |

The job validates settings, deploys via `cf` with the
Firebase credential supplied through a temporary secrets file, and verifies that
unauthenticated `/api/me` returns 401. The secrets file is removed on exit.
Future schema migrations must remain compatible with the running Worker until
deployment completes.

Both workflows can create `mymada-dictionary-ai-production` if missing.
Backend verifies its producer binding; Dictionary AI verifies the queue-only
consumer of the same name. Either can deploy first. Messages queued before
the consumer attaches expire after 24 hours on Workers Free. The consumer
binds Workers AI and the backend's `DictionaryReviewStore` RPC entrypoint.
Keep RPC changes compatible with the running counterpart. To pause reviews,
set `ENABLE_DICTIONARY_AI=false` and dispatch Backend. This removes the
producer and disables RPC claims while leaving the queue and consumer in
place. Skipped proposals are not automatically backfilled.

Production resources are `mymada-backend-production-sync` (D1) and private
`mymada-backend-production-segments` (R2). The first successful post-merge job
deploys `mymada-backend-production` and its Coordinator Durable Objects.
The production and staging service accounts are separate. Both currently use the existing Firebase
identity project; their Cloudflare data stores are separate.

Backend deployment does not distribute the Android client update or migrate
legacy records. Feature acceptance still follows the existing issues.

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
