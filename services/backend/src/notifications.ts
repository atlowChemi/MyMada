import { emailRetryWindowMs } from '@mymada/common/activation';
import { due, newTargets } from '@mymada/db/chat-notifications';
import { dueJobs, expireActivations, expireInvitations } from '@mymada/db/delivery';
import { batch } from 'reylo';
import type { Email, Notification } from '@mymada/notification-types';
import type { Context } from 'hono';
import type { ApiBindings, ApiEnv } from './http.ts';

export type NotificationBindings = Pick<ApiBindings, 'DB' | 'NOTIFICATIONS'>;

// Call only after the transaction commits. Recovery can republish an unclaimed row.
export function publishEmail(c: Context<ApiEnv>, body: Email) {
  c.executionCtx.waitUntil(c.env.NOTIFICATIONS.sendBatch([{ body }]));
}

// Only the consumer claims jobs. Failed or ambiguous publishes remain due for recovery.
export async function publishPending({ DB, NOTIFICATIONS }: NotificationBindings) {
  const now = Date.now();
  const window = { now, cutoff: now - emailRetryWindowMs };
  const [, , rows] = await batch(DB, [
    expireInvitations.bindParams(window),
    expireActivations.bindParams(window),
    dueJobs.bindParams(window),
  ]);
  if (!rows.length) return;
  const jobs = rows.map(({ event, request_id, installation_id }): Notification => {
    if (event === 'invitation') return { type: 'email', event, invitationId: request_id };
    if (event === 'activation') return { type: 'email', event, requestId: request_id };
    if (event === 'activation_approved' && installation_id)
      return { type: 'fcm', event, requestId: request_id, installationId: installation_id };
    throw new Error('Invalid scheduled notification');
  });
  for (let i = 0; i < jobs.length; i += 100)
    await NOTIFICATIONS.sendBatch(jobs.slice(i, i + 100).map((body) => ({ body })));
}

export async function publishMessage(
  { DB, NOTIFICATIONS }: NotificationBindings,
  messageId: string,
) {
  let after = '';
  for (;;) {
    const rows = await newTargets.run(DB, { messageId, after });
    if (!rows.length) return;
    await NOTIFICATIONS.sendBatch(
      rows.map(({ installation_id }) => ({
        body: { type: 'fcm', event: 'chat_message', messageId, installationId: installation_id },
      })),
    );
    if (rows.length < 100) return;
    after = rows[rows.length - 1]!.installation_id;
  }
}

export async function publishChat({ DB, NOTIFICATIONS }: NotificationBindings) {
  const rows = await due.run(DB, { now: Date.now() });
  if (rows.length)
    await NOTIFICATIONS.sendBatch(
      rows.map(({ message_id, installation_id }) => ({
        body: {
          type: 'fcm',
          event: 'chat_message',
          messageId: message_id,
          installationId: installation_id,
        },
      })),
    );
}
