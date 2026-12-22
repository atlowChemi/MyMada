import {
  claimNotification,
  notificationDevice,
  reviewTarget,
  saveNotification,
} from '@mymada/db/delivery';
import { claim, save, target } from '@mymada/db/chat-notifications';
import type { DeliveryBindings } from './bindings.ts';
import type { Push } from '@mymada/notification-types';
import { deliverHint } from './fcm.ts';
import { backoff, leaseTime } from './retry.ts';
import { reference } from './reference.ts';

export async function push(env: DeliveryBindings, job: Push, request: typeof fetch) {
  if (!env.FIREBASE_PROJECT_ID || !env.FIREBASE_SERVICE_ACCOUNT) throw new Error('FCM unavailable');
  const installation = reference(job.installationId);
  switch (job.event) {
    case 'chat_message': {
      const key = { message_id: reference(job.messageId), installation_id: installation };
      const lease = crypto.randomUUID();
      const now = Date.now();
      const row = await claim.run(env.DB, { ...key, lease, now, until: now + leaseTime });
      if (!row) return;
      const owner = { uid: row.owner_uid, installation };
      const device = await target.run(env.DB, { ...owner, message: key.message_id });
      const { outcome } = !device
        ? { outcome: 'target_unavailable' }
        : await deliverHint(
            env,
            owner,
            device.fcm_token,
            device.sender_kind === 'installation'
              ? { event: 'admin_chat' }
              : {
                  event: 'chat_message',
                  message_id: key.message_id,
                  room_id: device.room_id,
                  title: 'MyMada',
                  msg: 'You have a new message.',
                },
            request,
          );
      const next = now + backoff(row.attempts);
      const saved = await save.run(env.DB, {
        ...key,
        lease,
        outcome,
        next,
        completed: outcome === 'retryable_failure' ? null : Date.now(),
      });
      if (saved && outcome === 'retryable_failure' && row.attempts < 10) return next;
      return;
    }
    case 'activation_approved': {
      const id = reference(job.requestId);
      const lease = crypto.randomUUID();
      const now = Date.now();
      const row = await claimNotification.run(env.DB, {
        id,
        installation,
        lease,
        now,
        until: now + leaseTime,
      });
      if (!row) return;
      const device = await notificationDevice.run(env.DB, { id, installation });
      const { outcome, status, error } = !device
        ? { outcome: 'device_missing', status: null, error: null }
        : await deliverHint(
            env,
            { uid: device.user_uid, installation },
            device.fcm_token,
            {
              event: 'activation_email_sent',
              request_id: id,
              code: '',
              title: 'MyMada',
              msg: 'Your activation email is ready. Check your inbox.',
            },
            request,
          );
      const next = now + backoff(row.attempts);
      const saved = await saveNotification.run(env.DB, {
        id,
        installation,
        lease,
        outcome,
        next,
        completed: error ? null : Date.now(),
        error,
      });
      if (saved)
        console.info(
          JSON.stringify({
            event: 'activation_fcm_outcome',
            request_id: id,
            installation_id: installation,
            attempt: row.attempts,
            outcome,
            http_status: status,
            error,
          }),
        );
      if (saved && error && row.attempts < 10) return next;
      return;
    }
    case 'activation_request':
    case 'dictionary_submission': {
      const owner = { uid: reference(job.ownerUid), installation };
      const event = job.event === 'activation_request' ? 'admin_activation' : 'admin_dictionary';
      const id = reference(job.event === 'activation_request' ? job.requestId : job.suggestionId);
      const device = await reviewTarget.run(env.DB, { ...owner, event, id });
      if (
        device &&
        (await deliverHint(env, owner, device.fcm_token, { event }, request)).outcome ===
          'retryable_failure'
      )
        throw new Error('Retry review hint');
      return;
    }
    default:
      throw new Error('Unknown push');
  }
}
