import { JWT } from 'google-auth-library';
import { removeStaleToken } from '@mymada/db/devices';
import type { DeliveryBindings } from './bindings.ts';

async function sendFcmHint(
  env: DeliveryBindings,
  deviceToken: string,
  data: Record<string, string>,
  fetcher: typeof fetch,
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

export async function deliverHint(
  env: DeliveryBindings,
  owner: { uid: string; installation: string },
  token: string,
  data: Record<string, string>,
  fetcher: typeof fetch,
) {
  let status: number | null = null;
  if (!env.FIREBASE_PROJECT_ID || !env.FIREBASE_SERVICE_ACCOUNT)
    return { outcome: 'retryable_failure', status, error: 'fcm_configuration' };
  try {
    const response = await sendFcmHint(env, token, data, fetcher);
    status = response.status;
    const body = (await response.json()) as {
      name?: string;
      error?: { details?: { '@type'?: string; errorCode?: string }[] };
    };
    if (response.ok && typeof body.name === 'string' && body.name)
      return { outcome: 'accepted', status, error: null };
    if (
      response.status === 404 &&
      body.error?.details?.some(
        (detail) =>
          detail['@type'] === 'type.googleapis.com/google.firebase.fcm.v1.FcmError' &&
          detail.errorCode === 'UNREGISTERED',
      )
    ) {
      const removed = await removeStaleToken.run(env.DB, { ...owner, token });
      return {
        outcome: removed ? 'unregistered_removed' : 'unregistered_preserved',
        status,
        error: null,
      };
    }
    return { outcome: 'retryable_failure', status, error: `fcm_http_${status}` };
  } catch {
    return { outcome: 'retryable_failure', status, error: 'notification_failed' };
  }
}
