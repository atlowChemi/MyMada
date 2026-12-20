import type { ApiBindings } from './http.ts';
import { deliverDeviceHint } from './delivery.ts';
import claim from './queries/chat-notifications/claim.sql';
import due from './queries/chat-notifications/due.sql';
import save from './queries/chat-notifications/save.sql';
import target from './queries/chat-notifications/target.sql';

export async function deliverChatNotifications(env: ApiBindings, fetcher: typeof fetch = fetch) {
  const now = Date.now();
  const results = await due.run(env.DB, { now });
  for (const job of results) {
    const lease = crypto.randomUUID();
    const claimed = await claim.run(env.DB, { ...job, lease, now, until: now + 60_000 });
    if (!claimed) continue;
    const owner = { uid: claimed.owner_uid, installation: job.installation_id };
    const device = await target.run(env.DB, { ...owner, message: job.message_id });
    const outcome = !device
      ? 'target_unavailable'
      : await deliverDeviceHint(
          env,
          owner,
          device.fcm_token,
          device.sender_kind === 'installation'
            ? { event: 'admin_chat' }
            : {
                event: 'chat_message',
                message_id: job.message_id,
                room_id: device.room_id,
                title: 'MyMada',
                msg: 'You have a new message.',
              },
          fetcher,
        );
    await save.run(env.DB, {
      ...job,
      lease,
      completed: outcome === 'retryable_failure' ? null : Date.now(),
      outcome,
      next: now + Math.min(3600_000, 60_000 * 2 ** Math.min(claimed.attempts, 6)),
    });
  }
}
