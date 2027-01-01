import type { Email, Notification, NotificationFailure } from '@mymada/notification-types';

export type AlertWake = { wake(): Promise<void> };

// One payload-free RPC per batch, only after a new incident commits.
export function pendingAlerts(service?: AlertWake) {
  let pending = false;
  return {
    captured: (row: { occurrences: number } | null | undefined) => {
      if (row?.occurrences === 1) pending = true;
    },
    async flush() {
      if (!pending || !service) return;
      try {
        await service.wake();
      } catch {
        // Hourly recovery owns missed wakes. Never retry the original notification.
        console.error('Alerts wake unavailable');
      }
    },
  };
}

// Only current producer UUIDs are recoverable. Never copy arbitrary payload strings.
export const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
function reference(body: unknown) {
  if (!body || typeof body !== 'object' || Array.isArray(body)) return null;
  const job = body as Notification;
  let job_id: string;
  let installation_id = null;
  let owner = null;
  if (job.type === 'email') {
    if (job.event === 'activation') job_id = job.requestId;
    else if (job.event === 'invitation') job_id = job.invitationId;
    else return null;
  } else if (job.type === 'fcm') {
    installation_id = job.installationId;
    if (typeof installation_id !== 'string' || !uuid.test(installation_id)) return null;
    if (job.event === 'chat_message') job_id = job.messageId;
    else if (job.event === 'activation_approved') job_id = job.requestId;
    else if (job.event === 'activation_request' || job.event === 'dictionary_submission') {
      job_id = job.event === 'activation_request' ? job.requestId : job.suggestionId;
      owner = job.ownerUid;
      if (typeof owner !== 'string' || !owner.trim() || owner.length > 128) return null;
    } else return null;
  } else return null;
  if (
    typeof job_id !== 'string' ||
    !uuid.test(job_id) ||
    Object.keys(job).length !== (owner ? 5 : installation_id ? 4 : 3)
  )
    return null;
  return { channel: job.type, event: job.event, job_id, installation_id, owner };
}

export async function digest(fields: unknown[]) {
  const data = new TextEncoder().encode(JSON.stringify(fields));
  const bytes = new Uint8Array(await crypto.subtle.digest('SHA-256', data));
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

export function pushFailureReason(error: string | null, status?: number | null) {
  return status === 401 ||
    status === 403 ||
    error === 'fcm_http_401' ||
    error === 'fcm_http_403' ||
    error === 'fcm_configuration'
    ? 'configuration'
    : 'exhausted';
}

export function emailFailure(
  environment: NotificationFailure['environment'],
  event: Email['event'],
  id: string,
  job: { resend_count: number; attempts: number },
  reason: 'permanent' | 'configuration' | 'exhausted',
) {
  return failureRecord(
    {
      environment,
      source: 'provider',
      body:
        event === 'activation'
          ? { type: 'email', event, requestId: id }
          : { type: 'email', event, invitationId: id },
      deliveryId: `${event}/${id}/${job.resend_count}`,
      occurredAt: Date.now(),
      attempts: job.attempts || null,
      reason,
    },
    { requireChange: true },
  );
}

export async function failureRecord(
  failure: NotificationFailure,
  { requireChange = false, requireDueEmail = false } = {},
) {
  const { environment, source, occurredAt: now, attempts } = failure;
  const ref = reference(failure.body);
  const delivery_key = await digest([environment, source, failure.deliveryId]);
  const target_key = ref
    ? await digest([ref.event, ref.job_id, ref.installation_id, ref.owner])
    : delivery_key;
  const key = { environment, target_key, delivery_key, now };
  return {
    incident: {
      ...key,
      require_change: Number(requireChange),
      require_due_email: Number(requireDueEmail),
      id: crypto.randomUUID(),
      channel: ref?.channel ?? 'unknown',
      event: ref?.event ?? 'unknown',
      job_id: ref?.job_id ?? null,
      installation_id: ref?.installation_id ?? null,
    },
    occurrence: {
      ...key,
      source,
      attempts,
      reason: !ref ? 'malformed' : source === 'provider' ? failure.reason : 'unknown',
    },
  };
}
