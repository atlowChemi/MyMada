import type { DeliveryBindings } from './bindings.ts';
import { pendingAlerts } from '@mymada/common/alerts';
import type { Notification } from '@mymada/notification-types';
import { email } from './email.ts';
import { push } from './push.ts';

export async function consume(
  messages: readonly (Pick<Message<Notification>, 'body' | 'ack' | 'retry'> &
    Partial<Pick<Message, 'id' | 'attempts'>>)[],
  env: DeliveryBindings,
  request: typeof fetch = fetch,
) {
  const alerts = pendingAlerts(env.ALERTS);
  const delivery = { ...env, captured: alerts.captured };
  for (const message of messages) {
    try {
      const job = message.body;
      if (!env.DB) throw new Error('Delivery unavailable');
      let next: number | undefined;
      if (job.type === 'email') next = await email(delivery, job, request, message);
      else if (job.type === 'fcm') next = await push(delivery, job, request, message);
      else throw new Error('Unknown channel');
      // Provider attempts have their own D1 budget, independent of queue transport retries.
      if (next !== undefined) {
        const delaySeconds = Math.max(1, Math.ceil((next - Date.now()) / 1000));
        try {
          await env.NOTIFICATIONS.sendBatch([{ body: job, delaySeconds }]);
        } catch {
          message.retry({ delaySeconds });
          continue;
        }
      }
      message.ack();
    } catch {
      message.retry();
    }
  }
  await alerts.flush();
}
