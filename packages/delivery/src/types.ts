export interface DeliveryBindings {
  DB: D1Database;
  FIREBASE_PROJECT_ID: string;
  FIREBASE_SERVICE_ACCOUNT: string;
  ACTIVATION_KEY?: string;
  RESEND_API_KEY?: string;
  ACTIVATION_LINK_URL?: string;
  ADMIN_INVITATION_LINK_URL?: string;
}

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
