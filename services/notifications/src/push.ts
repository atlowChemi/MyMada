import { reviewTarget } from '@mymada/db/delivery';
import type { DeliveryBindings, Push } from '@mymada/delivery/types';
import { notifyActivation } from '@mymada/delivery';
import { deliverChatNotification, deliverHint } from '@mymada/delivery/chat';
import { reference } from './reference.ts';

export async function push(env: DeliveryBindings, job: Push, request: typeof fetch) {
  if (!env.FIREBASE_PROJECT_ID || !env.FIREBASE_SERVICE_ACCOUNT) throw new Error('FCM unavailable');
  const installation = reference(job.installationId);
  switch (job.event) {
    case 'chat_message':
      return deliverChatNotification(
        env,
        { message_id: reference(job.messageId), installation_id: installation },
        request,
      );
    case 'activation_approved':
      return notifyActivation(env, reference(job.requestId), installation, request);
    case 'activation_request':
    case 'dictionary_submission': {
      const owner = { uid: reference(job.ownerUid), installation };
      const event = job.event === 'activation_request' ? 'admin_activation' : 'admin_dictionary';
      const id = reference(job.event === 'activation_request' ? job.requestId : job.suggestionId);
      const device = await reviewTarget.run(env.DB, { ...owner, event, id });
      if (
        device &&
        (await deliverHint(env, owner, device.fcm_token, { event }, request)) ===
          'retryable_failure'
      )
        throw new Error('Retry review hint');
      return;
    }
    default:
      throw new Error('Unknown push');
  }
}
