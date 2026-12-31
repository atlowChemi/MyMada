import { failureRecord } from '@mymada/common/alerts';
import { captureIncident, recordOccurrence } from '@mymada/db/alerts';
import type { NotificationFailure } from '@mymada/notification-types';
import { batch } from 'reylo';
import type { AuthConfig } from '@mymada/common/firebase';
import { fanout } from './fanout.ts';
import { dispatch } from './delivery.ts';
import { report, snapshot } from './reports.ts';

export type Env = { DB: D1Database; ENVIRONMENT: NotificationFailure['environment'] } & (
  | { ENABLE_ALERT_DELIVERY?: undefined }
  | (AuthConfig & { ENABLE_ALERT_DELIVERY: 'true'; RESEND_API_KEY?: string })
);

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

export async function recover(env: Env) {
  if (env.ENABLE_ALERT_DELIVERY !== 'true' || env.ENVIRONMENT === 'production') return;
  try {
    await fanout(env);
  } finally {
    // A failed audience lookup must not block already committed deliveries.
    await dispatch(env, (id) => report(env.DB, id));
  }
}

export default {
  async queue(batch, env) {
    await consume(batch.messages, env);
    await recover(env);
  },
  async scheduled(_event, env) {
    if (env.ENABLE_ALERT_DELIVERY !== 'true' || env.ENVIRONMENT === 'production') return;
    try {
      await snapshot(env.DB);
    } finally {
      await recover(env);
    }
  },
} satisfies ExportedHandler<Env>;
