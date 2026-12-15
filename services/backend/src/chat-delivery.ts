import type { ApiBindings } from './http.ts';
import { sendFcmHint } from './delivery.ts';

export async function deliverChatNotifications(env: ApiBindings, fetcher: typeof fetch = fetch) {
  const now = Date.now();
  const { results } =
    await env.DB.prepare(`SELECT message_id,installation_id FROM chat_notifications
    WHERE completed_at IS NULL AND attempts<10 AND next_attempt_at<=? AND lease_until<=?
    ORDER BY next_attempt_at LIMIT 10`)
      .bind(now, now)
      .all<{ message_id: string; installation_id: string }>();
  for (const job of results) {
    const lease = crypto.randomUUID();
    const claimed =
      await env.DB.prepare(`UPDATE chat_notifications SET lease_id=?,lease_until=?,attempts=attempts+1
      WHERE message_id=? AND installation_id=? AND completed_at IS NULL
        AND attempts<10 AND next_attempt_at<=? AND lease_until<=? RETURNING owner_uid,attempts`)
        .bind(lease, now + 60_000, job.message_id, job.installation_id, now, now)
        .first<{ owner_uid: string; attempts: number }>();
    if (!claimed) continue;
    const message = await env.DB.prepare(
      'SELECT room_id FROM chat_messages WHERE id=? AND deleted_at IS NULL',
    )
      .bind(job.message_id)
      .first<{ room_id: string }>();
    const device = await env.DB.prepare(
      'SELECT fcm_token FROM user_devices WHERE user_uid=? AND installation_id=?',
    )
      .bind(claimed.owner_uid, job.installation_id)
      .first<{ fcm_token: string }>();
    let completed = !message || !device;
    let outcome = !message ? 'message_deleted' : !device ? 'device_missing' : 'retryable_failure';
    if (message && device) {
      try {
        const response = await sendFcmHint(
          env,
          device.fcm_token,
          {
            event: 'chat_message',
            message_id: job.message_id,
            room_id: message.room_id,
            title: 'MyMada',
            msg: 'You have a new message.',
          },
          fetcher,
        );
        const body = (await response.json()) as {
          name?: string;
          error?: { details?: { '@type'?: string; errorCode?: string }[] };
        };
        if (response.ok && typeof body.name === 'string') {
          completed = true;
          outcome = 'accepted';
        }
        if (
          response.status === 404 &&
          body.error?.details?.some(
            (detail) =>
              detail['@type'] === 'type.googleapis.com/google.firebase.fcm.v1.FcmError' &&
              detail.errorCode === 'UNREGISTERED',
          )
        ) {
          const removed = await env.DB.prepare(
            'DELETE FROM user_devices WHERE user_uid=? AND installation_id=? AND fcm_token=?',
          )
            .bind(claimed.owner_uid, job.installation_id, device.fcm_token)
            .run();
          completed = true;
          outcome = removed.meta.changes === 1 ? 'unregistered_removed' : 'unregistered_preserved';
        }
      } catch {
        /* The lease and stable message ID make interrupted hints retryable. */
      }
    }
    await env.DB.prepare(`UPDATE chat_notifications SET lease_until=0,completed_at=?,outcome=?,next_attempt_at=?
      WHERE message_id=? AND installation_id=? AND lease_id=?`)
      .bind(
        completed ? Date.now() : null,
        outcome,
        now + Math.min(3600_000, 60_000 * 2 ** Math.min(claimed.attempts, 6)),
        job.message_id,
        job.installation_id,
        lease,
      )
      .run();
  }
}
