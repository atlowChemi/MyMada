# Notification consumer

Run `pnpm --filter @mymada/notifications check` and `pnpm --filter @mymada/notifications test`
from the repository root. The test invokes the built Worker locally without publishing a message.

The production workflow on `master` creates missing queues and deploys the
consumer using the `backend-production` environment. Its Cloudflare API token
needs Queues read/write and Workers Scripts edit access. For staging, select
the intended Cloudflare account and run from this directory:

```sh
mode=staging
pnpm exec cf queues create --queue-name "mymada-notifications-$mode-dlq"
pnpm exec cf queues create --queue-name "mymada-notifications-$mode"
pnpm prepare-db
pnpm exec cf deploy --mode "$mode"
```

Keep producers disconnected until the Worker has D1 and provider bindings.
Without them each message retries independently, then moves to the dead-letter
queue after three retries. Dead letters expire under queue retention.

Use `Notification` from `@mymada/notification-types` for record references only. Email events
reference an existing delivery job. Each FCM event targets one installation so
retrying one device does not resend to others. Chat and activation delivery reuse
the backend's D1 claims and durable retry schedule. Admin review hints use queue
retries and check the current owner, grant and pending record at send time.
