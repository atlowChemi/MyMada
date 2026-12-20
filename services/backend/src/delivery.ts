import { JWT } from 'google-auth-library';
import { activationKeys, decrypt, emailMessage, encrypt } from './activation.ts';
import type { ApiBindings } from './http.ts';
import { batch } from 'reylo';
import activationFailed from './queries/delivery/activation-failed.sql';
import activationRecipient from './queries/delivery/activation-recipient.sql';
import activationSent from './queries/delivery/activation-sent.sql';
import claimActivation from './queries/delivery/claim-activation.sql';
import claimInvitation from './queries/delivery/claim-invitation.sql';
import claimNotification from './queries/delivery/claim-notification.sql';
import dueActivations from './queries/delivery/due-activations.sql';
import dueInvitations from './queries/delivery/due-invitations.sql';
import dueNotifications from './queries/delivery/due-notifications.sql';
import expireActivations from './queries/delivery/expire-activations.sql';
import expireInvitations from './queries/delivery/expire-invitations.sql';
import freezeActivation from './queries/delivery/freeze-activation.sql';
import invitationFailed from './queries/delivery/invitation-failed.sql';
import invitationRecipient from './queries/delivery/invitation-recipient.sql';
import invitationSent from './queries/delivery/invitation-sent.sql';
import notificationDevice from './queries/delivery/notification-device.sql';
import queueNotifications from './queries/delivery/queue-notifications.sql';
import saveNotification from './queries/delivery/save-notification.sql';
import removeStaleToken from './queries/devices/remove-stale-token.sql';
import claimReview from './queries/review-notifications/claim.sql';
import reviewTarget from './queries/review-notifications/target.sql';
import finishReview from './queries/review-notifications/finish.sql';
import retryReview from './queries/review-notifications/retry.sql';

const retryWindow = 23 * 60 * 60 * 1000;
const leaseTime = 60_000;
const backoff = (attempt: number) => Math.min(60 * 60_000, 60_000 * 2 ** Math.min(attempt, 6));

export async function sendFcmHint(
  env: ApiBindings,
  deviceToken: string,
  data: Record<string, string>,
  fetcher: typeof fetch = fetch,
) {
  const account = JSON.parse(env.FIREBASE_SERVICE_ACCOUNT);
  const client = new JWT({
    email: account.client_email,
    key: account.private_key,
    scopes: ['https://www.googleapis.com/auth/firebase.messaging'],
    transporterOptions: { fetchImplementation: fetcher },
  });
  const token = await client.authorize();
  if (!token.access_token) throw new Error('OAuth token unavailable');
  return fetcher(
    `https://fcm.googleapis.com/v1/projects/${env.FIREBASE_PROJECT_ID}/messages:send`,
    {
      method: 'POST',
      headers: {
        authorization: `Bearer ${token.access_token}`,
        'content-type': 'application/json',
      },
      body: JSON.stringify({
        message: {
          token: deviceToken,
          data,
          android: { ttl: '3600s', collapse_key: data.event },
        },
      }),
      signal: AbortSignal.timeout(15_000),
      redirect: 'manual',
    },
  );
}

export async function deliverDeviceHint(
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
    if (response.ok && typeof body.name === 'string') return 'accepted';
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
    // An interrupted hint remains retryable under its queue lease.
  }
  return 'retryable_failure';
}

export async function deliverReviewNotifications(
  env: ApiBindings,
  event: 'admin_activation' | 'admin_dictionary',
  fetcher: typeof fetch = fetch,
) {
  for (let i = 0; i < 10; i++) {
    const now = Date.now();
    const lease = crypto.randomUUID();
    const job = await claimReview.run(env.DB, { event, lease, now, until: now + leaseTime });
    if (!job) return;
    const key = { id: job.id, lease };
    const device = await reviewTarget.run(env.DB, key);
    if (device && job.attempts <= 10) {
      const owner = { uid: job.owner_uid, installation: job.installation_id };
      const outcome = await deliverDeviceHint(env, owner, device.fcm_token, { event }, fetcher);
      if (outcome === 'retryable_failure' && job.attempts < 10) {
        await retryReview.run(env.DB, { ...key, next: Date.now() + backoff(job.attempts) });
        continue;
      }
    }
    await finishReview.run(env.DB, key);
  }
}

export async function deliverEmail(
  env: ApiBindings,
  id: string,
  fetcher: typeof fetch = fetch,
  { invitation = false }: { invitation?: boolean } = {},
) {
  if (
    !env.RESEND_API_KEY ||
    !env.ACTIVATION_KEY ||
    !(invitation ? env.ADMIN_INVITATION_LINK_URL : env.ACTIVATION_LINK_URL)
  )
    return;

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

export async function notifyActivation(
  env: ApiBindings,
  id: string,
  installation: string,
  fetcher: typeof fetch = fetch,
) {
  const now = Date.now();
  const lease = crypto.randomUUID();
  const job = await claimNotification.run(env.DB, {
    id,
    installation,
    lease,
    now,
    until: now + leaseTime,
  });
  if (!job) return;
  const device = await notificationDevice.run(env.DB, { installation, id });
  let completed = !device;
  let error: string | null = null;
  let outcome = device ? 'retryable_failure' : 'device_missing';
  let httpStatus: number | null = null;
  if (device) {
    try {
      const response = await sendFcmHint(
        env,
        device.fcm_token,
        {
          event: 'activation_email_sent',
          request_id: id,
          code: '',
          title: 'MyMada',
          msg: 'Your activation email is ready. Check your inbox.',
        },
        fetcher,
      );
      httpStatus = response.status;
      const body = (await response.json()) as {
        name?: string;
        error?: { details?: { '@type'?: string; errorCode?: string }[] };
      };
      completed = response.ok && typeof body.name === 'string';
      if (completed) outcome = 'accepted';
      const unregistered = body.error?.details?.some(
        (detail) =>
          detail['@type'] === 'type.googleapis.com/google.firebase.fcm.v1.FcmError' &&
          detail.errorCode === 'UNREGISTERED',
      );
      if (response.status === 404 && unregistered) {
        // A concurrent rotation must not delete the replacement token.
        const removed = await removeStaleToken.run(env.DB, {
          uid: device.user_uid,
          installation,
          token: device.fcm_token,
        });
        outcome = removed ? 'unregistered_removed' : 'unregistered_preserved';
        completed = true;
      }
      if (!completed) error = `fcm_http_${response.status}`;
    } catch {
      error = 'notification_failed';
    }
  }
  const saved = await saveNotification.run(env.DB, {
    id,
    installation,
    lease,
    completed: completed ? Date.now() : null,
    error,
    outcome,
    next: now + backoff(job.attempts),
  });
  if (saved) {
    // Allowlisted metadata only: never log provider bodies, tokens or activation material.
    console.info(
      JSON.stringify({
        event: 'activation_fcm_outcome',
        request_id: id,
        installation_id: installation,
        attempt: job.attempts,
        outcome,
        http_status: httpStatus,
        error,
      }),
    );
  }
}

export async function deliverPending(env: ApiBindings) {
  const now = Date.now();
  const window = { now, cutoff: now - retryWindow };
  await expireInvitations.run(env.DB, window);
  const invitations = await dueInvitations.run(env.DB, window);
  for (const row of invitations)
    await deliverEmail(env, row.request_id, fetch, { invitation: true });
  // Resend retains idempotency keys for 24h. Never automatically resend an
  // ambiguous send outside that window; an explicit bounded resend gets a new key.
  await expireActivations.run(env.DB, window);
  const emails = await dueActivations.run(env.DB, window);
  // ponytail: bounded sequential batches; use a queue if ten jobs/minute becomes insufficient.
  for (const row of emails) await deliverEmail(env, row.request_id);
  const notifications = await dueNotifications.run(env.DB, { now });
  for (const row of notifications) await notifyActivation(env, row.request_id, row.installation_id);
}
