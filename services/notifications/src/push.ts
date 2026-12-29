import {
  claimNotification,
  notificationDevice,
  reviewTarget,
  saveNotification,
  unfinishedPush,
} from '@mymada/db/delivery';
import { captureIncident, recordOccurrence } from '@mymada/db/alerts';
import { failureRecord, pushFailureReason } from '@mymada/common/alerts';
import { batch } from 'reylo';
import { claim, save, target } from '@mymada/db/chat-notifications';
import type { DeliveryBindings } from './bindings.ts';
import type { Push } from '@mymada/notification-types';
import { deliverHint } from './fcm.ts';
import { backoff, leaseTime, queueRetries } from './retry.ts';
import { reference } from './reference.ts';

export async function push(
  env: DeliveryBindings,
  job: Push,
  request: typeof fetch,
  transport: Partial<Pick<Message, 'id' | 'attempts'>> = {},
) {
  const installation = reference(job.installationId);
  async function evidence(
    deliveryId: string,
    attempts: number,
    result: { status: number | null; error: string | null },
    { requireChange = true } = {},
  ) {
    const { incident, occurrence } = await failureRecord(
      {
        environment: env.ENVIRONMENT ?? 'development',
        source: 'provider',
        body: job,
        deliveryId: `fcm/${deliveryId}`,
        attempts,
        occurredAt: Date.now(),
        reason: pushFailureReason(result.error, result.status),
      },
      { requireChange },
    );
    return [captureIncident.bindParams(incident), recordOccurrence.bindParams(occurrence)] as const;
  }
  async function unclaimed(id: string) {
    // If the last outcome could not commit, preserve the transport retry/DLQ path.
    if (
      transport.attempts &&
      transport.attempts > 1 &&
      (await unfinishedPush.run(env.DB, { event: job.event, id, installation })).length
    )
      throw new Error('Final push outcome unknown');
    return undefined;
  }
  switch (job.event) {
    case 'chat_message': {
      const key = { message_id: reference(job.messageId), installation_id: installation };
      const lease = crypto.randomUUID();
      const now = Date.now();
      const row = await claim.run(env.DB, { ...key, lease, now, until: now + leaseTime });
      if (!row) return unclaimed(key.message_id);
      const owner = { uid: row.owner_uid, installation };
      const current = () => target.run(env.DB, { ...owner, message: key.message_id });
      const device = await current();
      const result = !device
        ? { outcome: 'target_unavailable', status: null, error: null }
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
      const { outcome } = result;
      const terminal = result.error && row.attempts === 10;
      const params = {
        ...key,
        lease,
        outcome,
        next,
        completed: result.error && !terminal ? null : Date.now(),
      };
      if (terminal && device && (await current())?.fcm_token === device.fcm_token) {
        const [, captured] = await batch(env.DB, [
          save.bindParams(params),
          ...(await evidence(lease, row.attempts, result)),
        ]);
        env.captured?.(captured);
        return;
      }
      const saved = await save.run(env.DB, params);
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
      if (!row) return unclaimed(id);
      const current = () => notificationDevice.run(env.DB, { id, installation });
      const device = await current();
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
      const terminal = error && (row.attempts === 10 || next >= (device?.expires_at ?? Infinity));
      const params = {
        id,
        installation,
        lease,
        outcome,
        next,
        completed: error && !terminal ? null : Date.now(),
        error,
      };
      const [saved, captured] =
        terminal && device && (await current())?.fcm_token === device.fcm_token
          ? await batch(env.DB, [
              saveNotification.bindParams(params),
              ...(await evidence(lease, row.attempts, { status, error })),
            ])
          : [await saveNotification.run(env.DB, params)];
      env.captured?.(captured);
      if (saved)
        console.info(
          JSON.stringify({
            event: 'activation_fcm_outcome',
            attempt: row.attempts,
            outcome,
            http_status: status,
            error,
          }),
        );
      if (saved && error && !terminal) return next;
      return;
    }
    case 'activation_request':
    case 'dictionary_submission': {
      const owner = { uid: reference(job.ownerUid), installation };
      const event = job.event === 'activation_request' ? 'admin_activation' : 'admin_dictionary';
      const id = reference(job.event === 'activation_request' ? job.requestId : job.suggestionId);
      const current = () => reviewTarget.run(env.DB, { ...owner, event, id });
      const device = await current();
      if (!device) return;
      const result = await deliverHint(env, owner, device.fcm_token, { event }, request);
      if (!result.error) return;
      if (transport.id && transport.attempts && transport.attempts > queueRetries) {
        if ((await current())?.fcm_token !== device.fcm_token) return;
        const [captured] = await batch(env.DB, [
          ...(await evidence(transport.id, transport.attempts, result, { requireChange: false })),
        ]);
        env.captured?.(captured);
      }
      throw new Error('Retry review hint');
    }
    default:
      throw new Error('Unknown push');
  }
}
