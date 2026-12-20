import type { ApiBindings } from './http.ts';
import { sendFcmHint } from './delivery.ts';
import claim from './queries/chat-notifications/claim.sql';
import due from './queries/chat-notifications/due.sql';
import save from './queries/chat-notifications/save.sql';
import target from './queries/chat-notifications/target.sql';
import removeStaleToken from './queries/devices/remove-stale-token.sql';

export async function deliverChatNotifications(env: ApiBindings, fetcher: typeof fetch = fetch) {
  const now = Date.now();
  const results = await due.run(env.DB, { now });
  for (const job of results) await deliverChatNotification(env, job, fetcher);
}

export async function deliverChatNotification(
  env: ApiBindings,
  job: { message_id: string; installation_id: string },
  fetcher: typeof fetch = fetch,
) {
  const now = Date.now();
  const lease = crypto.randomUUID();
  const claimed = await claim.run(env.DB, { ...job, lease, now, until: now + 60_000 });
  if (!claimed) return;
  const owner = { uid: claimed.owner_uid, installation: job.installation_id };
  const device = await target.run(env.DB, { ...owner, message: job.message_id });
  const outcome = !device
    ? 'target_unavailable'
    : await deliverHint(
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

export async function deliverHint(
  env: ApiBindings,
  owner: { uid: string; installation: string },
  token: string,
  data: Record<string, string>,
  fetcher: typeof fetch,
) {
  try {
    const response = await sendFcmHint(env, token, data, fetcher);
    const body = (await response.json()) as {
      name?: string;
      error?: { details?: { '@type'?: string; errorCode?: string }[] };
    };
    if (response.ok && typeof body.name === 'string' && body.name) return 'accepted';
    if (
      response.status === 404 &&
      body.error?.details?.some(
        (detail) =>
          detail['@type'] === 'type.googleapis.com/google.firebase.fcm.v1.FcmError' &&
          detail.errorCode === 'UNREGISTERED',
      )
    ) {
      const removed = await removeStaleToken.run(env.DB, { ...owner, token });
      return removed ? 'unregistered_removed' : 'unregistered_preserved';
    }
  } catch {
    /* The lease and stable message ID make interrupted hints retryable. */
  }
  return 'retryable_failure';
}
