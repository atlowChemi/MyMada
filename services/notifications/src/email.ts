import type { DeliveryBindings } from './bindings.ts';
import type { Email } from '@mymada/notification-types';
import { deliverEmail } from './resend.ts';
import { reference } from './reference.ts';

export async function email(env: DeliveryBindings, job: Email, request: typeof fetch) {
  const invitation = job.event === 'invitation';
  if (
    !env.RESEND_API_KEY ||
    !env.ACTIVATION_KEY ||
    !(invitation ? env.ADMIN_INVITATION_LINK_URL : env.ACTIVATION_LINK_URL)
  )
    throw new Error('Email unavailable');
  if (job.event === 'invitation')
    return deliverEmail(env, reference(job.invitationId), request, { invitation });
  if (job.event === 'activation')
    return deliverEmail(env, reference(job.requestId), request, { invitation });
  throw new Error('Unknown email');
}
