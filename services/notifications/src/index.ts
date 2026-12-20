import { deliverEmail, notifyActivation } from '../../backend/src/delivery.ts';
import { deliverChatNotification, deliverHint } from '../../backend/src/chat-delivery.ts';
import type { ApiBindings } from '../../backend/src/http.ts';
import reviewTarget from '../../backend/src/queries/delivery/review-target.sql';

type Email =
  | { type: 'email'; event: 'activation'; requestId: string }
  | { type: 'email'; event: 'invitation'; invitationId: string };

type Push = { installationId: string } & (
  | { type: 'fcm'; event: 'chat_message'; messageId: string }
  | { type: 'fcm'; event: 'activation_approved'; requestId: string }
  | { type: 'fcm'; event: 'activation_request'; requestId: string; ownerUid: string }
  | { type: 'fcm'; event: 'dictionary_submission'; suggestionId: string; ownerUid: string }
);

export type Notification = Email | Push;

function reference(value: unknown): string {
  if (typeof value !== 'string' || !value.trim() || value.length > 128)
    throw new Error('Invalid reference');
  return value;
}

async function email(env: ApiBindings, job: Email, request: typeof fetch) {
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

async function push(env: ApiBindings, job: Push, request: typeof fetch) {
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

export async function consume(
  messages: readonly Pick<Message<Notification>, 'body' | 'ack' | 'retry'>[],
  env: ApiBindings,
  request: typeof fetch = fetch,
) {
  for (const message of messages) {
    try {
      const job = message.body;
      if (!env.DB) throw new Error('Delivery unavailable');
      if (job.type === 'email') await email(env, job, request);
      else if (job.type === 'fcm') await push(env, job, request);
      else throw new Error('Unknown channel');
      // Existing leased jobs persist provider retries in D1. Review hints retry via Queues.
      message.ack();
    } catch {
      message.retry();
    }
  }
}

export default {
  queue(batch, env) {
    return consume(batch.messages, env);
  },
} satisfies ExportedHandler<ApiBindings, Notification>;
