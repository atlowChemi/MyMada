import type { AuthConfig } from '@mymada/common/firebase';
import { uuid } from '@mymada/common/alerts';
import type { AlertHint } from '@mymada/notification-types';
import { fcmOutcome, sendFcmHint, sendResend } from '@mymada/notification-providers';
import type { Channel, Submit } from './delivery.ts';

export type Report = { severity: AlertHint['severity']; text: string };

async function outcome(response: Response, channel: Channel) {
  const { status } = response;
  if (channel === 'fcm' && (response.ok || status === 404)) {
    const result = await fcmOutcome(response);
    if (result === 'unregistered') return 'ineligible';
    if (status === 404) return 'configuration';
    return result === 'accepted' ? 'accepted' : 'ambiguous';
  }
  if (response.ok) {
    const { id } = (await response.json()) as { id?: unknown };
    return typeof id === 'string' && id.trim() ? 'accepted' : 'ambiguous';
  }
  await response.body?.cancel();
  if (status === 401 || status === 403) return 'configuration';
  if (status === 408 || status === 409 || status === 429 || status >= 500) return 'temporary';
  return 'permanent';
}

// Reports must come from the immutable snapshot for this event, including on retries.
export function alertProviders(
  env: AuthConfig & { RESEND_API_KEY?: string },
  report: (eventId: string) => Promise<Report | null>,
  request: typeof fetch = fetch,
): Record<Channel, Submit> {
  return {
    async email({ id, kind, eventId, destination, signal }) {
      if (!uuid.test(id) || !uuid.test(eventId)) return 'permanent';
      if (!env.RESEND_API_KEY) return 'configuration';
      const status = kind === 'report';
      const text = status
        ? (await report(eventId))?.text
        : kind === 'outage'
          ? 'An alert channel is unavailable. Open Alerts in MyMada Admin.'
          : 'Notification delivery needs attention. Open Alerts in MyMada Admin.';
      if (!text) return 'unavailable';
      const body = JSON.stringify({
        from: 'MyMada <noreply@mymada.atlow.dev>',
        to: [destination],
        subject: status ? 'MyMada Admin: 48-hour status' : 'MyMada Admin: delivery alert',
        text,
      });
      return outcome(
        await sendResend(env.RESEND_API_KEY, `alert/${id}`, body, request, signal),
        'email',
      );
    },
    async fcm({ id, kind, eventId, destination, signal }) {
      if (!uuid.test(id) || !uuid.test(eventId)) return 'permanent';
      if (!env.FIREBASE_PROJECT_ID || !env.FIREBASE_SERVICE_ACCOUNT) return 'configuration';
      const status = kind === 'report';
      const severity = status ? (await report(eventId))?.severity : 'critical';
      if (!severity) return 'unavailable';
      const data: AlertHint = {
        event: status ? 'admin_alert_status' : 'admin_alert_incident',
        reference: eventId,
        delivery_id: id,
        severity,
        destination: 'alerts',
      };
      return outcome(
        await sendFcmHint(env, destination, data, request, {
          signal,
          priority: status ? 'NORMAL' : 'HIGH',
        }),
        'fcm',
      );
    },
  };
}
