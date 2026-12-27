import { failureRecord } from '@mymada/common/alerts';
import { captureIncident, recordOccurrence } from '@mymada/db/alerts';
import type { NotificationFailure } from '@mymada/notification-types';
import { batch } from 'reylo';

type Env = { DB: D1Database; ENVIRONMENT: NotificationFailure['environment'] };

export async function persist(db: D1Database, failure: NotificationFailure) {
  const { incident, occurrence } = await failureRecord(failure);
  await batch(db, [captureIncident.bindParams(incident), recordOccurrence.bindParams(occurrence)]);
}

export async function consume(
  messages: readonly Pick<Message, 'id' | 'body' | 'attempts' | 'ack' | 'retry'>[],
  env: Env,
) {
  for (const message of messages) {
    try {
      await persist(env.DB, {
        environment: env.ENVIRONMENT,
        source: 'dlq',
        deliveryId: message.id,
        body: message.body,
        attempts: message.attempts,
        occurredAt: Date.now(),
      });
    } catch {
      console.error('Dead letter persistence failed');
      message.retry({ delaySeconds: Math.min(900, 60 * 2 ** (message.attempts - 1)) });
      continue;
    }
    message.ack();
  }
}

export default {
  queue(batch, env) {
    return consume(batch.messages, env);
  },
} satisfies ExportedHandler<Env>;
