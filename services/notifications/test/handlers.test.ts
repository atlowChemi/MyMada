import assert from 'node:assert/strict';
import { test } from 'node:test';
import { claimActivation, claimInvitation, reviewTarget } from '@mymada/db/delivery';
import { claim } from '@mymada/db/chat-notifications';
import { email } from '../src/email.ts';
import { push } from '../src/push.ts';

// Query claims are mocked; unexpected database or network use must fail.
const env = {
  NOTIFICATIONS: {
    async sendBatch() {
      return assert.fail('Unexpected publish');
    },
  },
  DB: {} as D1Database,
  FIREBASE_PROJECT_ID: 'demo',
  FIREBASE_SERVICE_ACCOUNT: 'mock',
  RESEND_API_KEY: 'mock',
  ACTIVATION_KEY: 'mock',
  ACTIVATION_LINK_URL: 'https://example.invalid/activate',
  ADMIN_INVITATION_LINK_URL: 'https://example.invalid/invite',
};
const noSend: typeof fetch = async () => assert.fail('No recipient was claimed');

await test('email claims only the referenced job and refuses missing channel settings', async (t) => {
  const activation = t.mock.method(claimActivation, 'run', async () => null);
  const invitation = t.mock.method(claimInvitation, 'run', async () => null);
  const invite = { type: 'email', event: 'invitation', invitationId: 'invite' } as const;
  await assert.rejects(
    email({ ...env, ADMIN_INVITATION_LINK_URL: undefined }, invite, noSend),
    /Email unavailable/,
  );
  await email(env, invite, noSend);
  await email(env, { type: 'email', event: 'activation', requestId: 'request' }, noSend);
  assert.deepEqual(
    invitation.mock.calls.map((c) => c.arguments[1]?.id),
    ['invite'],
  );
  assert.deepEqual(
    activation.mock.calls.map((c) => c.arguments[1]?.id),
    ['request'],
  );
});

await test('FCM scopes each lookup to its installation and rejects invalid owner references', async (t) => {
  const chat = t.mock.method(claim, 'run', async () => null);
  const review = t.mock.method(reviewTarget, 'run', async () => null);
  const device = { type: 'fcm', installationId: 'device' } as const;
  const suggestion = {
    ...device,
    event: 'dictionary_submission',
    suggestionId: 'term',
    ownerUid: 'admin',
  } as const;
  await assert.rejects(push(env, { ...suggestion, ownerUid: ' ' }, noSend), /Invalid reference/);
  await push(env, suggestion, noSend);
  await push(env, { ...device, event: 'chat_message', messageId: 'message' }, noSend);
  assert.deepEqual(
    review.mock.calls.map((c) => c.arguments[1]),
    [{ installation: 'device', uid: 'admin', event: 'admin_dictionary', id: 'term' }],
  );
  assert.deepEqual(
    chat.mock.calls.map(({ arguments: [, job] }) => [job?.message_id, job?.installation_id]),
    [['message', 'device']],
  );
});
