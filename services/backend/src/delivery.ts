import { JWT } from 'google-auth-library';
import { activationKeys, decrypt, emailMessage, encrypt } from './activation.ts';
import type { ApiBindings } from './http.ts';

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
  const table = invitation ? 'invitation_emails' : 'activation_emails';
  const owner = invitation ? 'admin_invitations' : 'access_requests';
  const pending = invitation
    ? 'accepted_at IS NULL AND revoked_at IS NULL'
    : "status='approved' AND activated_at IS NULL";
  const now = Date.now();
  const lease = crypto.randomUUID();
  const claimed = await env.DB.prepare(`UPDATE ${table} SET
    lease_id=?, lease_until=?, attempts=attempts+1, first_attempt_at=coalesce(first_attempt_at,?)
    WHERE request_id=? AND sent_at IS NULL AND next_attempt_at<=? AND lease_until<=?
    AND (first_attempt_at IS NULL OR first_attempt_at>?)
    AND EXISTS (SELECT 1 FROM ${owner} WHERE id=request_id AND ${pending}
      AND expires_at>unixepoch('subsec')*1000)
    RETURNING encrypted_payload,resend_count,attempts`)
    .bind(lease, now + leaseTime, now, id, now, now, now - retryWindow)
    .first<{ encrypted_payload: string; resend_count: number; attempts: number }>();
  if (!claimed) return;
  const row = await env.DB.prepare(`SELECT email,expires_at FROM ${owner} WHERE id=?`)
    .bind(id)
    .first<{ email: string; expires_at: number }>();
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
        row!.email,
        row!.expires_at,
        payload.code,
        payload.token,
      );
      await env.DB.prepare(`UPDATE activation_emails SET encrypted_payload=?
        WHERE request_id=? AND lease_id=?`)
        .bind(await encrypt(keys.aes, id, payload), id, lease)
        .run();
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
      await env.DB.batch([
        env.DB.prepare(`UPDATE ${table} SET sent_at=?,provider_id=?,last_error=NULL,
          lease_until=0 WHERE request_id=? AND lease_id=?`).bind(
          Date.now(),
          accepted.id,
          id,
          lease,
        ),
        ...(!invitation
          ? [
              env.DB.prepare(`INSERT INTO activation_notifications(request_id,installation_id)
          SELECT ?,installation_id FROM user_devices WHERE user_uid=(
            SELECT installation_uid FROM access_requests WHERE id=?)
          AND EXISTS (SELECT 1 FROM activation_emails WHERE request_id=? AND lease_id=? AND sent_at IS NOT NULL)
          ON CONFLICT DO NOTHING`).bind(id, id, id, lease),
            ]
          : []),
      ]);
      return;
    }
    error = `resend_http_${response.status}`;
    // Provider response bodies may contain recipient addresses; never persist/log them.
    const delay = Number(response.headers.get('retry-after'));
    if (Number.isFinite(delay) && delay > 0) next = Math.max(next, now + delay * 1000);
    if (response.status === 400 || response.status === 422) next = row!.expires_at;
    await response.body?.cancel();
  } catch {
    // Includes ambiguous provider acceptance and database failures: same key, same bytes.
  }
  await env.DB.prepare(`UPDATE ${table} SET lease_until=0,last_error=?,next_attempt_at=?
    WHERE request_id=? AND lease_id=? AND sent_at IS NULL`)
    .bind(error, next, id, lease)
    .run();
}

export async function notifyActivation(
  env: ApiBindings,
  id: string,
  installation: string,
  fetcher: typeof fetch = fetch,
) {
  const now = Date.now();
  const lease = crypto.randomUUID();
  const job = await env.DB.prepare(`UPDATE activation_notifications SET
    lease_id=?,lease_until=?,attempts=attempts+1
    WHERE request_id=? AND installation_id=? AND completed_at IS NULL
      AND attempts<10 AND next_attempt_at<=? AND lease_until<=?
      AND EXISTS (SELECT 1 FROM activation_emails WHERE request_id=? AND sent_at IS NOT NULL)
      AND EXISTS (SELECT 1 FROM access_requests WHERE id=? AND activated_at IS NULL AND expires_at>?)
    RETURNING attempts`)
    .bind(lease, now + leaseTime, id, installation, now, now, id, id, now)
    .first<{ attempts: number }>();
  if (!job) return;
  const device = await env.DB.prepare(`SELECT user_uid,fcm_token FROM user_devices
    WHERE installation_id=? AND user_uid=(SELECT installation_uid FROM access_requests WHERE id=?)`)
    .bind(installation, id)
    .first<{ user_uid: string; fcm_token: string }>();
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
        const removed = await env.DB.prepare(`DELETE FROM user_devices
          WHERE user_uid=? AND installation_id=? AND fcm_token=?`)
          .bind(device.user_uid, installation, device.fcm_token)
          .run();
        outcome = removed.meta.changes === 1 ? 'unregistered_removed' : 'unregistered_preserved';
        completed = true;
      }
      if (!completed) error = `fcm_http_${response.status}`;
    } catch {
      error = 'notification_failed';
    }
  }
  const saved =
    await env.DB.prepare(`UPDATE activation_notifications SET completed_at=?,last_error=?,outcome=?,
    lease_until=0,next_attempt_at=? WHERE request_id=? AND installation_id=? AND lease_id=?`)
      .bind(
        completed ? Date.now() : null,
        error,
        outcome,
        now + backoff(job.attempts),
        id,
        installation,
        lease,
      )
      .run();
  if (saved.meta.changes === 1) {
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
  await env.DB.prepare(`UPDATE invitation_emails SET last_error='retry_window_elapsed'
    WHERE sent_at IS NULL AND first_attempt_at<=? AND lease_until<=?`)
    .bind(now - retryWindow, now)
    .run();
  const invitations = await env.DB.prepare(`SELECT e.request_id FROM invitation_emails e
    JOIN admin_invitations i ON i.id=e.request_id WHERE e.sent_at IS NULL
    AND e.next_attempt_at<=? AND e.lease_until<=?
    AND (e.first_attempt_at IS NULL OR e.first_attempt_at>?)
    AND i.accepted_at IS NULL AND i.revoked_at IS NULL AND i.expires_at>?
    ORDER BY e.next_attempt_at,e.created_at LIMIT 10`)
    .bind(now, now, now - retryWindow, now)
    .all<{ request_id: string }>();
  for (const row of invitations.results)
    await deliverEmail(env, row.request_id, fetch, { invitation: true });
  // Resend retains idempotency keys for 24h. Never automatically resend an
  // ambiguous send outside that window; an explicit bounded resend gets a new key.
  await env.DB.prepare(`UPDATE activation_emails SET last_error='retry_window_elapsed'
    WHERE sent_at IS NULL AND first_attempt_at<=? AND lease_until<=?
      AND last_error IS NOT 'retry_window_elapsed'`)
    .bind(now - retryWindow, now)
    .run();
  const { results: emails } = await env.DB.prepare(`SELECT e.request_id FROM activation_emails e
    JOIN access_requests r ON r.id=e.request_id WHERE e.sent_at IS NULL
      AND e.next_attempt_at<=? AND e.lease_until<=?
      AND (e.first_attempt_at IS NULL OR e.first_attempt_at>?)
      AND r.activated_at IS NULL AND r.expires_at>? ORDER BY e.next_attempt_at,e.created_at LIMIT 10`)
    .bind(now, now, now - retryWindow, now)
    .all<{ request_id: string }>();
  // ponytail: bounded sequential batches; use a queue if ten jobs/minute becomes insufficient.
  for (const row of emails) await deliverEmail(env, row.request_id);
  const { results: notifications } = await env.DB.prepare(`SELECT n.request_id,n.installation_id
    FROM activation_notifications n JOIN access_requests r ON r.id=n.request_id
    WHERE n.completed_at IS NULL AND n.attempts<10 AND n.next_attempt_at<=? AND n.lease_until<=?
      AND r.activated_at IS NULL AND r.expires_at>? ORDER BY n.next_attempt_at LIMIT 10`)
    .bind(now, now, now)
    .all<{ request_id: string; installation_id: string }>();
  for (const row of notifications) await notifyActivation(env, row.request_id, row.installation_id);
}
