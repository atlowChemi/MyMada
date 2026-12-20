import type { DeliveryBindings } from './bindings.ts';
import type { Notification } from '@mymada/notification-types';
import { email } from './email.ts';
import { push } from './push.ts';

export async function consume(
  messages: readonly Pick<Message<Notification>, 'body' | 'ack' | 'retry'>[],
  env: DeliveryBindings,
  request: typeof fetch = fetch,
) {
  for (const message of messages) {
    try {
      const job = message.body;
      if (!env.DB) throw new Error('Delivery unavailable');
      if (job.type === 'email') await email(env, job, request);
      else if (job.type === 'fcm') await push(env, job, request);
      else throw new Error('Unknown channel');
      // Existing leased jobs persist provider retries in D1. Review hints retry via Queues.
      message.ack();
    } catch {
      message.retry();
    }
  }
}
