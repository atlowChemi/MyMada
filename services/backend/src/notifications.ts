import { due } from '@mymada/db/chat-notifications';
import {
  dueActivations,
  dueInvitations,
  dueNotifications,
  expireActivations,
  expireInvitations,
} from '@mymada/db/delivery';
import type { Notification } from '@mymada/notification-types';
import type { ApiBindings } from './http.ts';

export type NotificationBindings = Pick<ApiBindings, 'DB' | 'NOTIFICATIONS'>;

// Only the consumer claims jobs. Failed or ambiguous publishes remain due for recovery.
export async function publishPending({ DB, NOTIFICATIONS }: NotificationBindings) {
  const now = Date.now();
  // Stop automatic retries before Resend's 24-hour idempotency window ends.
  const window = { now, cutoff: now - 23 * 60 * 60 * 1000 };
  await expireInvitations.run(DB, window);
  await expireActivations.run(DB, window);
  const jobs: Notification[] = [];
  for (const row of await dueInvitations.run(DB, window))
    jobs.push({ type: 'email', event: 'invitation', invitationId: row.request_id });
  for (const row of await dueActivations.run(DB, window))
    jobs.push({ type: 'email', event: 'activation', requestId: row.request_id });
  for (const row of await dueNotifications.run(DB, { now }))
    jobs.push({
      type: 'fcm',
      event: 'activation_approved',
      requestId: row.request_id,
      installationId: row.installation_id,
    });
  if (jobs.length) await NOTIFICATIONS.sendBatch(jobs.map((body) => ({ body })));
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
