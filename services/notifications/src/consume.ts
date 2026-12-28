import type { DeliveryBindings } from './bindings.ts';
import type { Notification } from '@mymada/notification-types';
import { email } from './email.ts';
import { push } from './push.ts';

export async function consume(
  messages: readonly (Pick<Message<Notification>, 'body' | 'ack' | 'retry'> &
    Partial<Pick<Message, 'id' | 'attempts'>>)[],
  env: DeliveryBindings,
  request: typeof fetch = fetch,
) {
  for (const message of messages) {
    try {
      const job = message.body;
      if (!env.DB) throw new Error('Delivery unavailable');
      let next: number | undefined;
      if (job.type === 'email') next = await email(env, job, request);
      else if (job.type === 'fcm') next = await push(env, job, request, message);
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
}
