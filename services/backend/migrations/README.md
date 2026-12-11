# Activation storage contract

`0001_access_requests.sql` is the first application migration (#297 / #245).
It creates private D1 tables alongside Syncular's own storage; it does not modify
the synthetic sync schema or expose a new API. The production deployment job runs
`cf d1 migrations apply "$BACKEND_D1_ID" --mode production --dir migrations` before
uploading the Worker. `cf` records applied filenames in `d1_migrations`; repeated
deployments apply only pending files. A migration failure stops deployment.
PR checks exercise this same runner against isolated local D1, including a second
no-op run and rollback/retry after a failed migration.

Merging this PR applies the schema during production deployment, but imports no
legacy records. Keep migrations backward-compatible with the currently running
Worker: schema changes precede code deployment, and a later Worker upload failure
does not undo a successfully applied migration. Never edit an applied migration;
add a new numbered file. Use the same command with `--mode staging` and the staging
database ID for staging deployments.

## States and invariants

Persist only the review decision: `pending`, `approved`, or `rejected`.
Activation is derived from `activated_at IS NOT NULL`; it is not another status.
An administrator can review a pending request once. An unactivated approved row
can receive its activation timestamp once. Rejected and activated rows are
immutable through updates. Approval fixes issuance and expiry (72 hours,
milliseconds), so resending never extends it. An activated installation cannot
submit again. No revocation state exists.

Expiry is derived as `status = 'approved' AND activated_at IS NULL AND expires_at <= now`;
it is not a stored status. **Activation takes precedence over expiry**, permanently.
An insert trigger checks for pending, activated or unexpired
approved requests inside the write transaction. Concurrent submissions cannot
both succeed. Reapplication inserts a new row without modifying the old approval;
no expiry sweep or lazy expiry write is required. Read APIs should present an
expired approval as expired. Rejected and expired requests remain in history.
Email is deliberately not unique.

Legacy rows have unique original keys, nullable original creation times, no UID,
and status `rejected` regardless of the original flags. `legacy_record` retains
the original private JSON including optional/unknown fields. Import time is
separate from creation/review time. The importer (#301) must compare an existing
record on conflict, not silently overwrite changed source data.

## Command contracts for the next slices

- Submission (#298): obtain UID and time from the authenticated server context;
  validate email and payload, reject unknown privileged fields, and bind SQL
  parameters. A stable request ID is the idempotency key. Same ID, owner and
  payload returns the existing row; a different owner/payload is a conflict
  without leaking that row. A different ID with an active request returns its
  safe status to its owner. Do not use `INSERT OR REPLACE`.
- Review (#298/#299): live administrator authorization precedes an update with
  `WHERE id = ? AND status = 'pending'`. Exactly one reviewer wins. A repeat of
  the same decision returns the recorded result; a conflicting decision returns
  already-reviewed. In one transaction, approval fixes issued/expiry times,
  inserts private credentials and enqueues durable email work. The email outbox
  is implemented with the provider/delivery slice, before review is exposed.
- Redemption (#299): verify the current authenticated owner, credential,
  expiry and attempt limit on the server. Conditional activation and credential
  consumption commit in one transaction; update the request only where
  `status = 'approved' AND activated_at IS NULL`. Require the expected affected-row
  counts; a repeated successful owner redemption returns already-activated.
  Database lifecycle checks are not credential validation or authorization.
- Credentials are private verifiers only: keyed SHA-256 for a short code, digest
  of a cryptographically random link token. Both use lowercase 64-character hex.
  Attempt counts never decrease and consumption cannot be overwritten.
  The delivery implementation must securely retain retryable message material;
  a verifier alone cannot reconstruct an email.

Never sync raw request tables, `legacy_record`, or credential rows to clients.
Owner-safe read projections and dynamic admin authorization belong to #298.
SQL constraints enforce storage invariants; the future API remains responsible
for authorization, trusted timestamps, validation and atomic multi-table writes.

## Verification

Run `pnpm --filter @mymada/backend test`. `activation.test.ts` checks the actual
SQL with SQLite and D1/Miniflare: active-request conflicts, transactional rollback,
conditional review, fixed expiry, reapplication/history, permanent activation,
credential consumption and lossless/idempotent legacy insertion.
