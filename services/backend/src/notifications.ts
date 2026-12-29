import { emailRetryWindowMs } from '@mymada/common/activation';
import { due, newTargets } from '@mymada/db/chat-notifications';
import {
  dueJobs,
  expiredEmails,
  expireActivations,
  expireInvitations,
  expiredPushes,
  expirePush,
} from '@mymada/db/delivery';
import { captureIncident, recordOccurrence } from '@mymada/db/alerts';
import {
  emailFailure,
  failureRecord,
  pendingAlerts,
  pushFailureReason,
  type AlertWake,
} from '@mymada/common/alerts';
import { batch } from 'reylo';
import type { Email, Notification, NotificationFailure } from '@mymada/notification-types';
import type { Context } from 'hono';
import type { ApiBindings, ApiEnv } from './http.ts';

export type NotificationBindings = Pick<ApiBindings, 'DB' | 'NOTIFICATIONS'> & {
  ENVIRONMENT?: NotificationFailure['environment'];
  ALERTS?: AlertWake;
};

// Call only after the transaction commits. Recovery can republish an unclaimed row.
export function publishEmail(c: Context<ApiEnv>, body: Email) {
  c.executionCtx.waitUntil(c.env.NOTIFICATIONS.sendBatch([{ body }]));
}

// Only the consumer claims jobs. Failed or ambiguous publishes remain due for recovery.
export async function publishPending({
  DB,
  NOTIFICATIONS,
  ALERTS,
  ENVIRONMENT = 'development',
}: NotificationBindings) {
  const now = Date.now();
  const alerts = pendingAlerts(ALERTS);
  const window = { now, cutoff: now - emailRetryWindowMs };
  const [expired, pushes, rows] = await batch(DB, [
    expiredEmails.bindParams(window),
    expiredPushes.bindParams({ now }),
    dueJobs.bindParams(window),
  ]);
  try {
    for (const job of pushes) {
      const {
        request_id: requestId,
        installation_id: installationId,
        lease_id: lease,
        attempts,
        last_error,
      } = job;
      const actionable = job.actionable && lease && attempts > 0;
      const params = {
        id: requestId,
        installation: installationId,
        now,
        lease,
        actionable: Number(!!actionable),
      };
      if (!actionable) {
        await expirePush.run(DB, params);
        continue;
      }
      const { incident, occurrence } = await failureRecord(
        {
          environment: ENVIRONMENT,
          source: 'provider',
          body: { type: 'fcm', event: 'activation_approved', requestId, installationId },
          deliveryId: `fcm/${lease}`,
          attempts,
          occurredAt: now,
          reason: pushFailureReason(last_error),
        },
        { requireChange: true },
      );
      const [, captured] = await batch(DB, [
        expirePush.bindParams(params),
        captureIncident.bindParams(incident),
        recordOccurrence.bindParams(occurrence),
      ]);
      alerts.captured(captured);
    }
    for (const job of expired) {
      const invitation = job.event === 'invitation';
      const params = {
        ...window,
        id: job.request_id,
        generation: job.resend_count,
        eligible: Number(job.eligible),
      };
      const expire = invitation ? expireInvitations : expireActivations;
      if (!job.eligible) {
        await expire.run(DB, params);
        continue;
      }
      const { incident, occurrence } = await emailFailure(
        ENVIRONMENT,
        invitation ? 'invitation' : 'activation',
        job.request_id,
        job,
        'exhausted',
      );
      const [, captured] = await batch(DB, [
        expire.bindParams(params),
        captureIncident.bindParams(incident),
        recordOccurrence.bindParams(occurrence),
      ]);
      alerts.captured(captured);
    }
  } finally {
    // A failure writing evidence must not starve unrelated queued work.
    const jobs = rows.map(({ event, request_id, installation_id }): Notification => {
      if (event === 'invitation') return { type: 'email', event, invitationId: request_id };
      if (event === 'activation') return { type: 'email', event, requestId: request_id };
      if (event === 'activation_approved' && installation_id)
        return { type: 'fcm', event, requestId: request_id, installationId: installation_id };
      throw new Error('Invalid scheduled notification');
    });
    try {
      for (let i = 0; i < jobs.length; i += 100)
        await NOTIFICATIONS.sendBatch(jobs.slice(i, i + 100).map((body) => ({ body })));
    } finally {
      await alerts.flush();
    }
  }
}

export async function publishMessage(
  { DB, NOTIFICATIONS }: NotificationBindings,
  messageId: string,
) {
  let after = '';
  for (;;) {
    const rows = await newTargets.run(DB, { messageId, after });
    if (!rows.length) return;
    await NOTIFICATIONS.sendBatch(
      rows.map(({ installation_id }) => ({
        body: { type: 'fcm', event: 'chat_message', messageId, installationId: installation_id },
      })),
    );
    if (rows.length < 100) return;
    after = rows[rows.length - 1]!.installation_id;
  }
}

export async function publishChat({ DB, NOTIFICATIONS }: NotificationBindings) {
  const rows = await due.run(DB, { now: Date.now() });
  if (rows.length)
    await NOTIFICATIONS.sendBatch(
      rows.map(({ message_id, installation_id }) => ({
        body: {
          type: 'fcm',
          event: 'chat_message',
          messageId: message_id,
          installationId: installation_id,
        },
      })),
    );
}
