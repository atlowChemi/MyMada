import type { ApiBindings } from './http.ts';
import { sendFcmHint } from './delivery.ts';
import claim from './queries/chat-notifications/claim.sql';
import due from './queries/chat-notifications/due.sql';
import getMessage from './queries/chat-notifications/message.sql';
import save from './queries/chat-notifications/save.sql';
import removeStaleToken from './queries/devices/remove-stale-token.sql';
import getToken from './queries/devices/get-token.sql';

export async function deliverChatNotifications(env: ApiBindings, fetcher: typeof fetch = fetch) {
  const now = Date.now();
  const results = await due.run(env.DB, { now });
  for (const job of results) {
    const lease = crypto.randomUUID();
    const claimed = await claim.run(env.DB, { ...job, lease, now, until: now + 60_000 });
    if (!claimed) continue;
    const message = await getMessage.run(env.DB, { id: job.message_id });
    const owner = { uid: claimed.owner_uid, installation: job.installation_id };
    const device = await getToken.run(env.DB, owner);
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
          const removed = await removeStaleToken.run(env.DB, { ...owner, token: device.fcm_token });
          completed = true;
          outcome = removed ? 'unregistered_removed' : 'unregistered_preserved';
        }
      } catch {
        /* The lease and stable message ID make interrupted hints retryable. */
      }
    }
    await save.run(env.DB, {
      ...job,
      lease,
      completed: completed ? Date.now() : null,
      outcome,
      next: now + Math.min(3600_000, 60_000 * 2 ** Math.min(claimed.attempts, 6)),
    });
  }
}
