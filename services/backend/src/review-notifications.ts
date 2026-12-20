import { reviewDevices } from '@mymada/db/delivery';
import type { ApiBindings } from './http.ts';

export type ReviewBindings = Pick<ApiBindings, 'DB' | 'NOTIFICATIONS'>;

// Publish before acknowledging the sync outbox row. The consumer checks the
// owner, grant and pending status again before resolving a token.
export async function publishReview(
  { DB, NOTIFICATIONS }: ReviewBindings,
  event: 'activation_request' | 'dictionary_submission',
  id: string,
) {
  if (!NOTIFICATIONS) return true;
  try {
    let after = '';
    for (;;) {
      const devices = await reviewDevices.run(DB, { event, id, after });
      if (!devices.length) return true;
      await NOTIFICATIONS.sendBatch(
        devices.map(({ user_uid, installation_id }) => {
          const target = {
            type: 'fcm',
            installationId: installation_id,
            ownerUid: user_uid,
          } as const;
          return {
            body:
              event === 'activation_request'
                ? { ...target, event, requestId: id }
                : { ...target, event, suggestionId: id },
          };
        }),
      );
      if (devices.length < 100) return true;
      after = devices[devices.length - 1]!.installation_id;
    }
  } catch {
    // Keep this row for the next sweep without aborting unrelated projections.
    console.error('Admin review publish failed; retaining sync event');
    return false;
  }
}
