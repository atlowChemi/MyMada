# Notification consumer

Run `pnpm --filter @mymada/notifications check` and `pnpm --filter @mymada/notifications test`
from the repository root. The test invokes the built Worker locally without publishing a message.

The production workflow on `master` creates missing queues and deploys the
consumer using the `backend-production` environment. Its Cloudflare API token
needs Queues read/write and Workers Scripts edit access. For staging, select
the intended Cloudflare account and set `CLOUDFLARE_ACCOUNT_ID`, `BACKEND_D1_ID`,
`FIREBASE_PROJECT_ID` and `BACKEND_URL` for staging. The Worker uses the backend's
existing D1 database. `ACTIVATION_LINK_URL` and `ADMIN_INVITATION_LINK_URL` default
to `/activate` and `/admin-invite` on that backend. Supply a private JSON secrets
file with `FIREBASE_SERVICE_ACCOUNT`, `ACTIVATION_KEY` and `RESEND_API_KEY` for
the same environment, then run from this directory:

```sh
mode=staging
pnpm exec cf queues create --queue-name "mymada-notifications-$mode-dlq"
pnpm exec cf queues create --queue-name "mymada-notifications-$mode"
pnpm prepare-db
pnpm exec cf deploy --mode "$mode" --secrets-file "$SECRETS_FILE"
```

Deploy the consumer before the backend producer for each environment.
The consumer also binds its own queue as `NOTIFICATIONS` to publish activation
pushes and delayed retries. Queue transport failures retry independently, then
move to the dead-letter queue after three retries. [Alerts](../alerts/README.md)
captures dead letters when enabled. Unconsumed messages expire under queue retention.

Use `Notification` from `@mymada/notification-types` for record references only. Email events
reference an existing delivery job. Each FCM event targets one installation so
retrying one device does not resend to others. Chat and activation delivery reuse
the backend's D1 claims and durable retry schedule. After a transient failure
the consumer publishes a fresh delayed reference before acknowledging the
original. If that publish fails it retries the original with the same delay.
The backend reconciles missed handoffs hourly. Admin review hints use queue
retries and check the current owner, grant and pending record at send time.

For activation and invitation email, HTTP 400/422 or a retry that would reach
the request expiry or the 23-hour provider deadline records an incident in the
same D1 transaction as the failed attempt. Hourly recovery checks up to ten
expired jobs per email type, including abandoned leases. The Resend key identifies
the generation across both paths. Accepted, activated or revoked work is excluded.
Exhaustion after a timeout means acceptance is unknown. No alert is sent here.

Missing email credentials or link settings use the normal queue retry budget.
On the final attempt, atomically record a configuration failure only for a due,
unclaimed, still-eligible job, then acknowledge. A storage failure preserves the
queue retry/DLQ path. This check never starts the Resend window or changes the
frozen payload. Hourly recovery can publish the job after configuration returns.
For this outcome attempts count queue deliveries, not Resend submissions.

Chat and activation pushes record failure with the last outcome at attempt ten,
or when the next activation retry would reach expiry. A redelivery with an
uncommitted tenth outcome retries toward the DLQ without submitting to FCM
again. Acceptance is unknown in that case. Review hints record provider failure
on the last queue attempt and still dead-letter. Both observations share one
open incident. Missing FCM settings follow the same retry budgets. Terminal
401/403 and missing settings are configuration failures. A stale token, changed
target or lost grant at the final check suppresses provider evidence.

Hourly backend recovery checks the first 100 due activation pushes and closes
up to ten expired or already activated targets. Only a saved retryable failure
for a still-owned MyMada installation creates an incident at expiry. An
abandoned lease leaves acceptance unknown. No expired push is replayed.
During a queue outage, older due work can delay this reconciliation.
