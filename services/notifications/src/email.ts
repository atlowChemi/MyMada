import type { DeliveryBindings, Email } from '@mymada/delivery/types';
import { deliverEmail } from '@mymada/delivery';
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
  if (job.event === 'activation') return deliverEmail(env, reference(job.requestId), request);
  throw new Error('Unknown email');
}
