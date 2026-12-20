import {
  activationFailed,
  activationRecipient,
  activationSent,
  claimActivation,
  claimInvitation,
  freezeActivation,
  invitationFailed,
  invitationRecipient,
  invitationSent,
  queueNotifications,
} from '@mymada/db/delivery';
import { activationKeys, decrypt, emailMessage, encrypt } from '@mymada/common/activation';
import { batch } from 'reylo';
import type { DeliveryBindings } from './bindings.ts';
import { backoff, leaseTime } from './retry.ts';

const retryWindow = 23 * 60 * 60 * 1000;
export async function deliverEmail(
  env: DeliveryBindings,
  id: string,
  fetcher: typeof fetch,
  { invitation }: { invitation: boolean },
) {
  const now = Date.now();
  const lease = crypto.randomUUID();
  const claimed = await (invitation ? claimInvitation : claimActivation).run(env.DB, {
    id,
    lease,
    now,
    until: now + leaseTime,
    cutoff: now - retryWindow,
  });
  if (!claimed) return;
  const row = await (invitation ? invitationRecipient : activationRecipient).run(env.DB, { id });
  if (row?.expires_at == null) return;
  let error = 'delivery_failed';
  let next = now + backoff(claimed.attempts);
  try {
    const keys = await activationKeys(env.ACTIVATION_KEY);
    const payload = await decrypt(keys.aes, id, claimed.encrypted_payload);
    // Freeze bytes before contacting Resend, including jobs issued by the previous Worker.
    if (!payload.message) {
      if (invitation) throw new Error('Missing frozen invitation message');
      payload.message = emailMessage(
        env.ACTIVATION_LINK_URL!,
        id,
        row.email,
        row.expires_at,
        payload.code,
        payload.token,
      );
      await freezeActivation.run(env.DB, {
        id,
        lease,
        payload: await encrypt(keys.aes, id, payload),
      });
    }
    const response = await fetcher('https://api.resend.com/emails', {
      method: 'POST',
      headers: {
        authorization: `Bearer ${env.RESEND_API_KEY}`,
        'content-type': 'application/json',
        'idempotency-key': `${invitation ? 'invitation' : 'activation'}/${id}/${claimed.resend_count}`,
      },
      body: payload.message,
      signal: AbortSignal.timeout(15_000),
      redirect: 'manual',
    });
    if (response.ok) {
      const accepted = (await response.json()) as { id?: unknown };
      if (typeof accepted.id !== 'string' || !accepted.id) throw new Error('Invalid acceptance');
      const sent = { id, lease, sent: Date.now(), provider: accepted.id };
      if (invitation) await invitationSent.run(env.DB, sent);
      else
        await batch(env.DB, [
          activationSent.bindParams(sent),
          queueNotifications.bindParams({ id, lease }),
        ]);
      return;
    }
    error = `resend_http_${response.status}`;
    // Provider response bodies may contain recipient addresses; never persist/log them.
    const delay = Number(response.headers.get('retry-after'));
    if (Number.isFinite(delay) && delay > 0) next = Math.max(next, now + delay * 1000);
    if (response.status === 400 || response.status === 422) next = row.expires_at;
    await response.body?.cancel();
  } catch {
    // Includes ambiguous provider acceptance and database failures: same key, same bytes.
  }
  await (invitation ? invitationFailed : activationFailed).run(env.DB, { id, lease, error, next });
}
