export type DictionaryReview = { type: 'dictionary.evaluate' } & (
  | { term: string }
  | { suggestion: string }
);

export type Email =
  | { type: 'email'; event: 'activation'; requestId: string }
  | { type: 'email'; event: 'invitation'; invitationId: string };

export type Push = { installationId: string } & (
  | { type: 'fcm'; event: 'chat_message'; messageId: string }
  | { type: 'fcm'; event: 'activation_approved'; requestId: string }
  | { type: 'fcm'; event: 'activation_request'; requestId: string; ownerUid: string }
  | { type: 'fcm'; event: 'dictionary_submission'; suggestionId: string; ownerUid: string }
);

export type Notification = Email | Push;

// Data-only Admin navigation hints. Never authorize access from these fields.
export type AlertHint = {
  event: 'admin_alert_incident' | 'admin_alert_status';
  reference: string;
  delivery_id: string;
  severity: 'healthy' | 'attention' | 'critical' | 'unavailable';
  destination: 'alerts';
};

export type NotificationFailure = {
  environment: 'development' | 'staging' | 'production';
  deliveryId: string;
  attempts: number | null;
  occurredAt: number;
} & (
  | { source: 'dlq'; body: unknown }
  | { source: 'provider'; body: Notification; reason: 'permanent' | 'exhausted' | 'configuration' }
);
