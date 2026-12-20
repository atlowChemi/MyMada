import { due } from '@mymada/db/chat-notifications';
import { dueJobs, expireActivations, expireInvitations } from '@mymada/db/delivery';
import { batch } from 'reylo';
import type { Notification } from '@mymada/notification-types';
import type { ApiBindings } from './http.ts';

export type NotificationBindings = Pick<ApiBindings, 'DB' | 'NOTIFICATIONS'>;

// Only the consumer claims jobs. Failed or ambiguous publishes remain due for recovery.
export async function publishPending({ DB, NOTIFICATIONS }: NotificationBindings) {
  const now = Date.now();
  // Stop automatic retries before Resend's 24-hour idempotency window ends.
  const window = { now, cutoff: now - 23 * 60 * 60 * 1000 };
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
  await NOTIFICATIONS.sendBatch(jobs.map((body) => ({ body })));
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
