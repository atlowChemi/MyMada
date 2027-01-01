# Notification failure retention

Notifications owns `mymada-notifications-{mode}` and its `-dlq`. Alerts consumes
only the latter and stores evidence in the matching backend D1 database. It has
no HTTP endpoint, producer or automatic replay. Notifications and the backend
also write provider incidents directly to D1.

## Rollout and rollback

1. Apply the backend migration `20261227132622_alert_incidents.sql` first. Verify
   the migration receipt, permission projections and both tables. Confirm the
   Notifications consumer routes to the matching DLQ after three retries. Check
   backlog age and consumer ownership before attaching Alerts.
2. For development run `pnpm --filter @mymada/alerts test` with disposable local
   D1. For staging, provision the staging queues through Notifications, select
   the staging account and backend D1 with `CLOUDFLARE_ACCOUNT_ID` and
   `BACKEND_D1_ID`, and use `pnpm prepare-db` then `pnpm exec cf deploy --mode staging`
   here. Verify the staging consumer and database binding before exercising fixtures.
3. After production approval set the **repository** variable `ALERTS_SCHEMA_READY=true`
   and dispatch **Alerts** on `master`. Subsequent relevant pushes deploy independently.
   Use the `backend-production` environment's account, D1 ID and Cloudflare token
   with Worker deployment and Queue read/write permissions. The deployment checks
   routing before and after attachment. Verify the active version, environment,
   database and consumer; do not inject production messages.
4. To stop deployments unset the variable. This leaves the running consumer in
   place. Roll back to a compatible version or detach only the Alerts consumer
   from the DLQ. Preserve the queues and D1 evidence. Never roll the permission
   editor back past the explicit revocation guard while grants are live.

Each message commits its incident and occurrence together before acknowledgment.
On storage failure, retry just that message after 60, 120, 240, 480, then 900
seconds (100 retries maximum). There is no second dead-letter hop. If the
consumer or D1 remains unavailable past retention (24 hours on Free), evidence
can be lost. Check queue age, retries and Worker errors independently.

## Access and handoff

There is no automatic grant. Bootstrap the first recipient via a separately
approved, single-UID operator migration. Verify a live, enabled Firebase identity
and an existing active manager with `admin_permissions:view` and
`admin_permissions:add`. Pin its reviewed `permissions_revision`, require the
grant to be absent and a unique migration receipt unused, and atomically insert
`alert:view`, advance the revision and record the before/after permission arrays
in `permission_audit` with the migration actor. Verify the receipt, directory
projection and session. Never reseed a revoked grant or use bulk legacy import.
The first `alert:resolve` grant requires separate approval and the same audited
procedure with `alert:view` already present. Subsequent delegation requires
possession. Before rolling back to a backend unaware of `alert:resolve`, freeze
permission edits and invitations to prevent silent removal by older editors.

Page `viewers` by UID and `installations` by installation ID per viewer (25 per
page). These are candidates only. Before every send, `resolveTarget` checks a
live Firebase account and then D1. Treat a lookup error as unavailable, never
as an empty audience. A null result means skip this target. Use the returned
destination only in memory. Deduplicate each event by `destinationKey` and pass
that key back on retries. A changed address invalidates the email intent;
a rotated token remains usable for the same owned Admin installation. Firebase
account lookup is a shared dependency for both channels. No credentials are
bound to Alerts until delivery rollout.

`enqueueDelivery` binds one intent per event, channel and destination key.
Keep the same event UUID when retrying fanout. Each dispatch claims up to two
due jobs per channel for 90 seconds. Providers must honor the 15-second abort
signal. Use the delivery UUID as the Resend idempotency key and FCM client
deduplication reference. Reuse identical email content. Acceptance means
provider submission only. Lost responses or commits can cause duplicate FCM
delivery; an abandoned lease consumes one of six attempts. Temporary, unknown
and lookup failures become eligible after 1, 2, 4, 8 and 16 minutes, subject
to a 23-hour deadline from enqueue. These times are lower bounds, not polls.
Backend hourly maintenance deletes at most 50 finished receipts after 30 days.

## Incident dispatch (nonproduction only)

Apply migrations through `20270101103905_alert_cleanup_counts.sql` before rollout.
For an authorized isolated environment only, use `ENABLE_ALERT_DELIVERY=true`
with the matching Firebase project, D1 and provider secrets below. Production
rejects this flag. Unset it and redeploy to stop sending while retaining pending
work. `ALERTS_SCHEMA_READY` controls deployment independently.

Deploy Alerts first, then enable the same flag for Notifications and the backend
to bind `ALERTS` to the matching `IncidentWake` RPC. Disable the callers first
on rollback. A batch that commits new provider incidents calls `wake()` once,
without arguments, after normal queue handling. RPC failure leaves the signals
for hourly recovery and cannot change a message's acknowledgement.

On RPC, after a DLQ batch and hourly, transfer up to 25 open signals to one durable
group in a transaction. Each wake expands one page (up to four accounts and
25 devices per account), saving the delivery intents and cursor together.
Retry empty groups or unavailable lookups after an hour. `no_recipients` means
no eligible destinations were found during enumeration, not a delivery result.
If all group members close, skip outstanding submissions. Backend maintenance
prunes up to 25 completed groups per hour after 30 days. Large audiences can
take multiple wakes.

## Alert channel health

`alert_channel_health` retains each channel's last acceptance, last accepted
report and last terminal failure category/time beyond receipt cleanup. Missing
observations are unknown. Ineligible targets and pending retries do not change
health. Configuration errors and exhausted temporary provider responses create
one durable notice for the other channel. Ambiguous acceptance, lookup failures
and individual permanent rejections are recorded without declaring an outage.

The next wake processes the notice with the usual grant and ownership checks.
The failed delivery UUID identifies the notice. Stop submissions after 23 hours
or a new acceptance on the affected channel. Limit notices to one per continuous
outage and at most one per channel per 24 hours. Failed notices update health
without generating more notices. Both channels can fail silently; inspect D1
if expected reports stop.

## 48-hour measurements

`alert_periods` keeps one aggregate row per active 48-hour UTC window, anchored
at 1970-01-01 00:00 UTC, inclusive start and exclusive end. Keep these anonymous
counts after receipt cleanup (at most 183 rows per year). The migration records
when counting began. `periodCounts` returns no row for an incomplete, misaligned
or still-open window. A covered window with no recorded events returns zeroes.

- Count committed Resend acceptances for activations and invitations and FCM
  acceptances for activation and chat. A successful retry is an acceptance
  after multiple claims in the same send generation. An explicit resend starts
  another generation. Provider acceptance does not prove delivery or reading.
- Count recorded stale-token removals for activation and chat separately.
  Preserved rotated tokens and unavailable targets do not count as removals.
  A window starting before cleanup measurement began has unavailable cleanup
  data. Admin review hints have no durable success or cleanup receipt. Exclude
  Alerts' own submissions. Uncommitted or ambiguous outcomes can be missing.
- Count distinct recorded terminal provider occurrences and DLQ observations
  separately, even for the same incident. DLQ time is observation time; verify
  consumer coverage independently. Count resolutions separately from dismissals.
  These measurements alone cannot establish overall health.

## Scheduled status reports

Only the enabled hourly Alerts trigger checks for a new window. It freezes the
latest completed interval ending after measurement began, including quiet and
partially observed windows. After an interruption it skips older windows and
reports the gap since the last snapshot. The first snapshot has no predecessor.
The interval end is unique. Inserting the snapshot creates its fanout in the
same transaction. Keep the anonymous report text and UUID alongside the counts
for history and retry consistency. Later evidence cannot change a sent report.

The report includes open incidents of any age and channel observations as of
snapshot time. Open incidents or an active outage are critical. Missing counts
or missing recent report acceptance on either channel make status unavailable.
Recorded failures, DLQ observations or skipped windows need attention. Healthy
applies only to the measured paths described above. A total outage cannot
announce itself. Independently check for missed reports and queue retention.

Email and Admin push use the normal Alerts recipient checks and independent
retry limits. Stop expanding or submitting an older report at the next UTC
boundary. Report status is an observation, never a reason to replay a job.
Disable delivery before reverting to a Worker without report support.

## Capacity checks before enabling delivery

Check current account usage and limits before rollout or clearing a backlog:

- [D1 Free](https://developers.cloudflare.com/d1/platform/pricing/) shares
  5 million rows read and 100,000 rows written daily across the account.
  Index maintenance and triggers count. Each recorded acceptance, removal,
  occurrence or closure adds one aggregate write. Counting outstanding incidents
  scales with the open set. Disabled delivery adds no report polling.
- [Queues](https://developers.cloudflare.com/queues/platform/pricing/) charges
  operations for writes, reads and deletes, including retries and DLQ traffic.
  Check remaining daily operations and the 24-hour Free retention window.
  Alerts does not enqueue outbound messages.
- Budget one [Resend](https://resend.com/pricing) email per eligible address
  per event and one [FCM](https://firebase.google.com/docs/cloud-messaging/throttling-and-quotas)
  request per eligible Admin installation, plus retries. Check the actual Resend
  daily/monthly allowance and team rate limit, Firebase project minute quota
  and Firebase Auth lookup quota. Ordinary notifications share provider capacity.
  An incident burst can exhaust these limits even with bounded fanout. Check
  provider throttling and queue age before increasing throughput.

## Direct delivery and Admin push contract

Alerts calls the shared HTTP transports in `services/notifications/providers`
directly. It has no dependency on the normal queue or Notifications Worker at
runtime. Before enabling delivery, bind `RESEND_API_KEY` for the verified sender
and `FIREBASE_PROJECT_ID` / `FIREBASE_SERVICE_ACCOUNT` for account lookup and
FCM on the matching project. Both paths require D1, Cloudflare and Firebase Auth.
Use an immutable report snapshot for every attempt. Submit one Resend request
per address with `alert/<delivery UUID>` as its idempotency key.

FCM data is `AlertHint` in `@mymada/notification-types`. All fields are strings:

| Field         | Incident or channel outage | 48-hour report                                      |
| ------------- | -------------------------- | --------------------------------------------------- |
| `event`       | `admin_alert_incident`     | `admin_alert_status`                                |
| `severity`    | `critical`                 | `healthy`, `attention`, `critical` or `unavailable` |
| `reference`   | Opaque event UUID          | Opaque report UUID                                  |
| `delivery_id` | Stable delivery UUID       | Stable delivery UUID                                |
| `destination` | `alerts`                   | `alerts`                                            |

Use the event name as the collapse key and a one-hour TTL. FCM transport
priority is HIGH for incidents and NORMAL for reports. Android controls local
channel importance separately. Deduplicate on `delivery_id`, display generic
localized text and reauthorize before opening the dashboard. Treat the hint as
untrusted. It contains no provider details, account data, links or message text.

- `NotificationFailure` identifies the environment, source, stable delivery ID,
  reference-only body, occurrence time (Unix ms) and optional attempts. Pass
  `failureRecord`'s `incident` and `occurrence` to `captureIncident` and
  `recordOccurrence` in that order in one Reylo batch. For provider failures
  use a stable job/installation/attempt identity, including the send generation
  for an explicit resend. Reasons: `exhausted`, `permanent`, `configuration`.
  DLQ attempts count consumer deliveries, not provider attempts. The original
  reason is unknown. Unsupported envelopes produce `malformed` evidence without
  job references and must never be replayed.
- One open incident per environment, event, job UUID, installation and (for
  review hints) original owner. Compare the derived target key with the current
  owner before recovery. Never reconstruct a destination from stored evidence.
  Delivery digests suppress redelivery even after resolution while receipts remain.
  Distinct observations share the incident and retain separate source facts.
- `notify_at` is a durable pending signal until group creation. The push
  reference identifies a group; the dashboard remains authoritative.
- Page open rows by descending `(last_at,id)`. A reviewed resolution or dismissal
  must atomically set state, `resolved_at` and null `notify_at` with its audit.
  Open evidence persists indefinitely. Hourly backend maintenance removes up to
  100 observations across the oldest 25 closed incidents aged at least 30 days,
  then deletes only empty expired parents. Extend cleanup for future action records.
