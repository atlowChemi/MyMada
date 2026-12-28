import { fcmOutcome, sendFcmHint } from '@mymada/notification-providers';
import { removeStaleToken } from '@mymada/db/devices';
import type { DeliveryBindings } from './bindings.ts';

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
    const result = await fcmOutcome(response);
    if (result === 'accepted') return { outcome: 'accepted', status, error: null };
    if (result === 'unregistered') {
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
