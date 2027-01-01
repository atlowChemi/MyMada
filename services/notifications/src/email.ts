import type { DeliveryBindings } from './bindings.ts';
import type { Email } from '@mymada/notification-types';
import { deliverEmail } from './resend.ts';
import { reference } from './reference.ts';
import { failureRecord } from '@mymada/common/alerts';
import { captureIncident, recordOccurrence } from '@mymada/db/alerts';
import { batch } from 'reylo';
import { queueRetries } from './retry.ts';

export async function email(
  env: DeliveryBindings,
  job: Email,
  request: typeof fetch,
  transport: Partial<Pick<Message, 'id' | 'attempts'>> = {},
) {
  const invitation = job.event === 'invitation';
  if (
    !env.RESEND_API_KEY ||
    !env.ACTIVATION_KEY ||
    !(invitation ? env.ADMIN_INVITATION_LINK_URL : env.ACTIVATION_LINK_URL)
  ) {
    if (!transport.id || !transport.attempts || transport.attempts <= queueRetries)
      throw new Error('Email unavailable');
    // No provider call was possible. Keep the original job due for hourly recovery.
    const { incident, occurrence } = await failureRecord(
      {
        environment: env.ENVIRONMENT ?? 'development',
        source: 'provider',
        reason: 'configuration',
        body: job,
        deliveryId: `email/configuration/${transport.id}`,
        attempts: transport.attempts,
        occurredAt: Date.now(),
      },
      { requireDueEmail: true },
    );
    if (incident.channel !== 'email') throw new Error('Invalid email reference');
    const [captured] = await batch(env.DB, [
      captureIncident.bindParams(incident),
      recordOccurrence.bindParams(occurrence),
    ]);
    env.captured?.(captured);
    return;
  }
  if (job.event === 'invitation')
    return deliverEmail(env, reference(job.invitationId), request, { invitation });
  if (job.event === 'activation')
    return deliverEmail(env, reference(job.requestId), request, { invitation });
  throw new Error('Unknown email');
}
