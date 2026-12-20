import assert from 'node:assert/strict';
import { test } from 'node:test';
import { due } from '@mymada/db/chat-notifications';
import {
  dueActivations,
  dueInvitations,
  dueNotifications,
  expireActivations,
  expireInvitations,
} from '@mymada/db/delivery';
import { deliverPending } from '../src/delivery.ts';
import { deliverChatNotifications } from '../src/chat-delivery.ts';
import type { ApiBindings } from '../src/http.ts';

await test('failed publishes leave claims to the consumer and retry only record references', async (t) => {
  t.mock.method(expireActivations, 'run', async () => {});
  t.mock.method(expireInvitations, 'run', async () => {});
  const row = { request_id: 'request', installation_id: 'phone', fcm_token: 'private' };
  t.mock.method(dueInvitations, 'run', async () => [{ request_id: 'invite', email: 'private' }]);
  t.mock.method(dueActivations, 'run', async () => [row]);
  t.mock.method(dueNotifications, 'run', async () => [row]);
  t.mock.method(due, 'run', async () => [{ ...row, message_id: 'message' }]);
  const batches: unknown[] = [];
  const env: ApiBindings = {
    DB: {} as D1Database,
    FIREBASE_PROJECT_ID: 'demo',
    FIREBASE_SERVICE_ACCOUNT: '',
    NOTIFICATIONS: {
      async sendBatch(messages) {
        batches.push(Array.from(messages));
        if (batches.length === 1) throw new Error('Queue unavailable');
        return { metadata: { metrics: { backlogBytes: 0, backlogCount: 0 } } };
      },
    },
  };
  await assert.rejects(deliverPending(env), /Queue unavailable/);
  await deliverPending(env);
  await deliverChatNotifications(env, async () => assert.fail('Unexpected direct delivery'));
  const scheduled = [
    { body: { type: 'email', event: 'invitation', invitationId: 'invite' } },
    { body: { type: 'email', event: 'activation', requestId: 'request' } },
    {
      body: {
        type: 'fcm',
        event: 'activation_approved',
        requestId: 'request',
        installationId: 'phone',
      },
    },
  ];
  assert.deepEqual(batches, [
    scheduled,
    scheduled,
    [
      {
        body: { type: 'fcm', event: 'chat_message', messageId: 'message', installationId: 'phone' },
      },
    ],
  ]);
});
