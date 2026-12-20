import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Miniflare } from 'miniflare';
import { migrationStatements } from '@mymada/db/migrations';
import { publishReview, type ReviewBindings } from '../src/review-notifications.ts';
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

await test('review fanout pages only current Admin installations with the matching grant', async (t) => {
  const mf = new Miniflare({
    workers: [
      {
        config: {
          name: 'reviews',
          compatibilityDate: '2026-12-08',
          env: { DB: { type: 'd1', name: 'reviews' } },
          manifest: {
            mainModule: 'index.js',
            modules: { 'index.js': { type: 'esm', contents: 'export default {}' } },
          },
        },
      },
    ],
  });
  t.after(() => mf.dispose());
  const DB = await mf.getD1Database('DB');
  for (const sql of migrationStatements()) await DB.prepare(sql).run();
  const phone = crypto.randomUUID();
  await DB.batch([
    DB.prepare("INSERT INTO users(firebase_uid) VALUES ('codes'),('editor'),('owner')"),
    DB.prepare(
      "INSERT INTO user_permissions VALUES ('codes','codes:view'),('editor','dictionary:view')",
    ),
    DB.prepare(`INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at,app)
      VALUES ('editor',?,'private',1,'admin'),('editor',?,'other-app',1,'mymada'),('owner',?,'no-grant',1,'admin')`).bind(
      phone,
      crypto.randomUUID(),
      crypto.randomUUID(),
    ),
    DB.prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
      VALUES ('request','owner','Name','user@example.invalid','Reason','pending',1)`),
    DB.prepare(`INSERT INTO dictionary_suggestions(id,owner_id,name,definition,version,updated_at)
      VALUES ('term','owner','Private','Private','v1',1)`),
    DB.prepare(`WITH RECURSIVE ids(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM ids WHERE i<101)
      INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at,app)
      SELECT 'codes',printf('%036d',i),'token-'||i,1,'admin' FROM ids`),
  ]);
  const batches: unknown[][] = [];
  const env: ReviewBindings = {
    DB,
    NOTIFICATIONS: {
      async sendBatch(messages) {
        batches.push(Array.from(messages, (m) => m.body));
        return { metadata: { metrics: { backlogBytes: 0, backlogCount: 0 } } };
      },
    },
  };
  assert.equal(
    await publishReview(
      {
        DB,
        NOTIFICATIONS: {
          async sendBatch() {
            throw new Error('offline');
          },
        },
      },
      'dictionary_submission',
      'term',
    ),
    false,
  );
  assert.equal(await publishReview(env, 'dictionary_submission', 'term'), true);
  await publishReview(env, 'activation_request', 'request');
  await DB.prepare("DELETE FROM user_permissions WHERE permission='dictionary:view'").run();
  await publishReview(env, 'dictionary_submission', 'term');
  await publishReview(env, 'activation_request', 'missing');
  assert.deepEqual(
    batches.map((batch) => batch.length),
    [1, 100, 1],
  );
  assert.deepEqual(batches[0], [
    {
      type: 'fcm',
      event: 'dictionary_submission',
      installationId: phone,
      ownerUid: 'editor',
      suggestionId: 'term',
    },
  ]);
  assert.deepEqual(
    batches.slice(1).flat(),
    Array.from({ length: 101 }, (_, i) => ({
      type: 'fcm',
      event: 'activation_request',
      installationId: String(i + 1).padStart(36, '0'),
      ownerUid: 'codes',
      requestId: 'request',
    })),
  );
});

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
