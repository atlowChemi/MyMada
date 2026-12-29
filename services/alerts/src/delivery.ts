import { emailRetryWindowMs } from '@mymada/common/activation';
import { claimDeliveries, currentDelivery, saveDelivery } from '@mymada/db/alerts';
import { resolveTarget } from './recipients.ts';
import { alertProviders, type Report } from './providers.ts';

export type Channel = 'email' | 'fcm';
type Outcome =
  | 'accepted'
  | 'temporary'
  | 'ambiguous'
  | 'permanent'
  | 'configuration'
  | 'ineligible'
  | 'unavailable';
export type Submit = (request: {
  id: string;
  kind: string;
  eventId: string;
  destination: string;
  signal: AbortSignal;
}) => Promise<Outcome>;

const maxAttempts = 6;
const leaseMs = 90_000;
const timeoutMs = 15_000;

// Do not abandon sibling submissions after one database write fails.
async function settle(work: Promise<void>[]) {
  const results = await Promise.allSettled(work);
  if (results.some((result) => result.status === 'rejected'))
    throw new Error('Alert delivery storage unavailable');
}

export async function dispatch(
  env: Parameters<typeof resolveTarget>[0] & { RESEND_API_KEY?: string },
  report: (eventId: string) => Promise<Report | null>,
  {
    lookup,
    request,
  }: { lookup?: Parameters<typeof resolveTarget>[2]; request?: typeof fetch } = {},
) {
  const providers = alertProviders(env, report, request);
  async function deliver(channel: Channel) {
    const now = Date.now();
    const lease = crypto.randomUUID();
    const until = now + leaseMs;
    const jobs = await claimDeliveries.run(env.DB, { channel, lease, now, until });
    await settle(
      jobs.map(async (job) => {
        const {
          id,
          attempts,
          user_uid: uid,
          installation_id: installation,
          destination_key: destinationKey,
        } = job;
        const deadline = job.created_at + emailRetryWindowMs;
        async function submit(): Promise<Outcome> {
          // A crash may have consumed the final attempt without saving its result.
          if (attempts > maxAttempts || Date.now() + timeoutMs >= deadline) return 'ambiguous';
          const target =
            channel === 'email'
              ? ({ channel, uid, destinationKey } as const)
              : ({ channel, uid, installation: installation!, destinationKey } as const);
          const resolved = await resolveTarget(env, target, lookup).catch(() => undefined);
          if (resolved === undefined) return 'unavailable';
          if (!resolved) return 'ineligible';
          const current = await currentDelivery.run(env.DB, { id, lease, now: Date.now() });
          if (Date.now() + timeoutMs >= Math.min(until, deadline)) return 'unavailable';
          if (!current) return 'ineligible';
          try {
            return await providers[channel]({
              id,
              kind: job.kind,
              eventId: job.event_id,
              destination: resolved.destination,
              signal: AbortSignal.timeout(timeoutMs),
            });
          } catch {
            // Provider acceptance is unknown. Keep the same opaque key on retry.
            return 'ambiguous';
          }
        }
        const outcome = await submit();
        const finished = Date.now();
        const retry = finished + 60_000 * 2 ** (attempts - 1);
        const retryable =
          outcome === 'temporary' || outcome === 'unavailable' || outcome === 'ambiguous';
        await saveDelivery.run(env.DB, {
          id,
          lease,
          outcome,
          now: finished,
          next: retryable && attempts < maxAttempts && retry + timeoutMs < deadline ? retry : null,
        });
      }),
    );
  }
  await settle([deliver('email'), deliver('fcm')]);
}
