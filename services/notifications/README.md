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
pnpm exec cf deploy --mode "$mode"
```

Keep producers disconnected until delivery providers are wired. The consumer
requests retries for unexpected batches, then Cloudflare moves them to the
dead-letter queue after three retries. Dead letters expire under queue retention.
Only send record references, never credentials, addresses, tokens or message content.
