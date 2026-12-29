import { JWT } from 'google-auth-library';

export async function fcmOutcome(response: Response) {
  const body = (await response.json()) as {
    name?: string;
    error?: { details?: { '@type'?: string; errorCode?: string }[] };
  };
  if (response.ok && typeof body.name === 'string' && body.name.trim()) return 'accepted';
  if (
    response.status === 404 &&
    body.error?.details?.some(
      (detail) =>
        detail['@type'] === 'type.googleapis.com/google.firebase.fcm.v1.FcmError' &&
        detail.errorCode === 'UNREGISTERED',
    )
  )
    return 'unregistered';
  return 'failed';
}

export function sendResend(
  key: string,
  idempotencyKey: string,
  body: string,
  fetcher: typeof fetch,
  signal = AbortSignal.timeout(15_000),
) {
  return fetcher('https://api.resend.com/emails', {
    method: 'POST',
    headers: {
      authorization: `Bearer ${key}`,
      'content-type': 'application/json',
      'idempotency-key': idempotencyKey,
    },
    body,
    signal,
    redirect: 'manual',
  });
}

export async function sendFcmHint(
  env: { FIREBASE_PROJECT_ID: string; FIREBASE_SERVICE_ACCOUNT: string },
  deviceToken: string,
  data: Record<string, string>,
  fetcher: typeof fetch,
  { signal, priority }: { signal?: AbortSignal; priority?: 'HIGH' | 'NORMAL' } = {},
) {
  const account = JSON.parse(env.FIREBASE_SERVICE_ACCOUNT);
  const authorize: typeof fetch = signal
    ? (url, init) => fetcher(url, { ...init, signal, redirect: 'manual' })
    : fetcher;
  const client = new JWT({
    email: account.client_email,
    key: account.private_key,
    scopes: ['https://www.googleapis.com/auth/firebase.messaging'],
    transporterOptions: { fetchImplementation: authorize },
  });
  const token = await client.authorize();
  signal?.throwIfAborted();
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
          android: { ttl: '3600s', collapse_key: data.event, priority },
        },
      }),
      signal: signal ?? AbortSignal.timeout(15_000),
      redirect: 'manual',
    },
  );
}
