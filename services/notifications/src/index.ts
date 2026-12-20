export type Notification =
  | { type: 'email'; event: 'activation'; requestId: string }
  | { type: 'email'; event: 'invitation'; invitationId: string }
  | { type: 'fcm'; event: 'chat_message'; messageId: string }
  | { type: 'fcm'; event: 'activation_request' | 'activation_approved'; requestId: string }
  | { type: 'fcm'; event: 'dictionary_submission'; suggestionId: string };

export default {
  queue(batch: Pick<MessageBatch<Notification>, 'retryAll'>) {
    // Until providers are connected, quarantine unexpected work rather than
    // implicitly acknowledging it as delivered. Never log message bodies.
    batch.retryAll();
  },
} satisfies ExportedHandler<unknown, Notification>;
