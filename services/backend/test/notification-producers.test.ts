import assert from 'node:assert/strict';
import { test, type TestContext } from 'node:test';
import { Miniflare } from 'miniflare';
import { migrationStatements } from '@mymada/db/migrations';
import { publishReview } from '../src/review-notifications.ts';
import { publishPending, publishChat, type NotificationBindings } from '../src/notifications.ts';

async function database(t: TestContext) {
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
  return DB;
}

await test('review fanout pages only current Admin installations with the matching grant', async (t) => {
  const DB = await database(t);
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
  const env: NotificationBindings = {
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
  const DB = await database(t);
  const now = Date.now();
  const invites = Array.from({ length: 12 }, () => crypto.randomUUID());
  await DB.batch([
    DB.prepare("INSERT INTO users(firebase_uid) VALUES ('admin')"),
    ...invites.flatMap((id, i) => [
      DB.prepare(`INSERT INTO admin_invitations(id,email,inviter_uid,inviter_auth_time,permissions,token_verifier,created_at,expires_at,revision)
        VALUES (?,?,'admin',1,'[]',?,1,?,'revision')`).bind(
        id,
        `${i}@example.invalid`,
        'a'.repeat(64),
        now + 60000,
      ),
      DB.prepare(`INSERT INTO invitation_emails(request_id,encrypted_payload,created_at,queued_at,first_attempt_at)
        VALUES (?,'private',?,1,?)`).bind(id, i, i === 0 ? now - 86400000 : null),
    ]),
    DB.prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
      VALUES ('request','owner','Name','user@example.invalid','Reason','pending',1)`),
    DB.prepare(
      `UPDATE access_requests SET status='approved',reviewed_by='admin',reviewed_at=2,issued_at=?,expires_at=?`,
    ).bind(now, now + 259200000),
    DB.prepare(
      "INSERT INTO activation_emails(request_id,encrypted_payload,created_at) VALUES ('request','private',1)",
    ),
    DB.prepare(
      "INSERT INTO activation_notifications(request_id,installation_id) VALUES ('request','phone')",
    ),
    DB.prepare(
      "INSERT INTO chat_notifications(message_id,installation_id,owner_uid) VALUES ('message','phone','owner')",
    ),
  ]);
  const batches: unknown[] = [];
  let wakes = 0;
  const env: NotificationBindings = {
    DB,
    ALERTS: {
      async wake() {
        wakes++;
      },
    },
    NOTIFICATIONS: {
      async sendBatch(messages) {
        batches.push(Array.from(messages));
        if (batches.length === 1) throw new Error('Queue unavailable');
        return { metadata: { metrics: { backlogBytes: 0, backlogCount: 0 } } };
      },
    },
  };
  await assert.rejects(publishPending(env), /Queue unavailable/);
  assert.equal(wakes, 1);
  assert.equal(
    await DB.prepare('SELECT last_error FROM invitation_emails WHERE request_id=?')
      .bind(invites[0])
      .first('last_error'),
    'retry_window_elapsed',
  );
  await DB.prepare(`CREATE TRIGGER prevent_rewrite BEFORE UPDATE ON invitation_emails
    WHEN OLD.last_error='retry_window_elapsed' BEGIN SELECT RAISE(ABORT,'duplicate expiry'); END`).run();
  await publishPending(env);
  await publishChat(env);
  assert.equal(wakes, 1);
  assert.deepEqual(
    await DB.prepare(`SELECT event,job_id,reason,occurrences FROM alert_incidents
    JOIN alert_occurrences ON incident_id=id`).first(),
    {
      event: 'invitation',
      job_id: invites[0],
      reason: 'exhausted',
      occurrences: 1,
    },
  );
  const scheduled = [
    ...invites
      .slice(1)
      .map((invitationId) => ({ body: { type: 'email', event: 'invitation', invitationId } })),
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
  await DB.prepare('UPDATE activation_emails SET first_attempt_at=?,lease_until=?')
    .bind(now - 86400000, now + 60000)
    .run();
  await publishPending(env);
  assert.equal(
    await DB.prepare('SELECT last_error FROM activation_emails').first('last_error'),
    null,
  );
  await DB.prepare('UPDATE activation_emails SET lease_until=0').run();
  await publishPending(env);
  assert.equal(
    await DB.prepare('SELECT last_error FROM activation_emails').first('last_error'),
    'retry_window_elapsed',
  );
  await DB.prepare('UPDATE activation_emails SET first_attempt_at=NULL,last_error=NULL').run();
  await publishPending(env);
  assert.deepEqual(batches.at(-1), scheduled);
});

await test('hourly recovery closes expired activation pushes and records only current failed targets', async (t) => {
  const DB = await database(t);
  const id = crypto.randomUUID();
  const now = Date.now();
  t.mock.method(Date, 'now', () => now);
  const [phone, missing, activeLease, unknown, unsent] = Array.from({ length: 5 }, () =>
    crypto.randomUUID(),
  );
  await DB.batch([
    DB.prepare("INSERT INTO users(firebase_uid) VALUES ('owner')"),
    DB.prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
      VALUES (?,'owner','Name','user@example.invalid','Reason','pending',1)`).bind(id),
    DB.prepare(
      `UPDATE access_requests SET status='approved',reviewed_by='admin',reviewed_at=2,issued_at=?,expires_at=?`,
    ).bind(now - 259200000, now),
    ...[phone, activeLease, unknown, unsent].map((installation) =>
      DB.prepare(
        "INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES ('owner',?,?,1)",
      ).bind(installation, crypto.randomUUID()),
    ),
    ...[phone, missing, activeLease, unknown].map((installation) =>
      DB.prepare(`INSERT INTO activation_notifications
      (request_id,installation_id,attempts,lease_id,lease_until,next_attempt_at,outcome,last_error)
      VALUES (?,?,2,?,?,?,'retryable_failure','fcm_http_403')`).bind(
        id,
        installation,
        crypto.randomUUID(),
        installation === activeLease ? now + 1 : installation === unknown ? now - 1 : 0,
        now - 1,
      ),
    ),
    DB.prepare(
      'INSERT INTO activation_notifications(request_id,installation_id) VALUES (?,?)',
    ).bind(id, unsent),
  ]);
  const sweep = () =>
    publishPending({
      DB,
      NOTIFICATIONS: {
        async sendBatch() {
          return assert.fail('expired work must not send');
        },
      },
    });
  await DB.prepare(`CREATE TRIGGER fail_capture BEFORE INSERT ON alert_occurrences
    BEGIN SELECT RAISE(ABORT,'storage unavailable'); END`).run();
  await assert.rejects(sweep(), /storage unavailable/);
  assert.equal(
    await DB.prepare('SELECT completed_at FROM activation_notifications WHERE installation_id=?')
      .bind(phone)
      .first('completed_at'),
    null,
  );
  await DB.prepare('DROP TRIGGER fail_capture').run();
  await Promise.all([sweep(), sweep()]);
  assert.deepEqual(
    (
      await DB.prepare(`SELECT installation_id,occurrences,reason,attempts FROM alert_incidents
    JOIN alert_occurrences ON incident_id=id`).all()
    ).results,
    [{ installation_id: phone, occurrences: 1, reason: 'configuration', attempts: 2 }],
  );
  assert.deepEqual(
    (
      await DB.prepare(
        'SELECT installation_id FROM activation_notifications WHERE completed_at IS NULL',
      ).all()
    ).results,
    [{ installation_id: activeLease }],
  );
});

await test('both email queues expire unleased retries at exactly 23 hours', async (t) => {
  const DB = await database(t);
  const now = Date.UTC(2030, 0, 2);
  const cutoff = Date.UTC(2030, 0, 1, 1);
  const invitationId = crypto.randomUUID();
  t.mock.method(Date, 'now', () => now);
  await DB.batch([
    DB.prepare("INSERT INTO users(firebase_uid) VALUES ('admin')"),
    DB.prepare(`INSERT INTO admin_invitations(id,email,inviter_uid,inviter_auth_time,permissions,token_verifier,created_at,expires_at,revision)
      VALUES (?,'invite@example.invalid','admin',1,'[]',?,1,?,'revision')`).bind(
      invitationId,
      'a'.repeat(64),
      now + 60000,
    ),
    DB.prepare(`INSERT INTO invitation_emails(request_id,encrypted_payload,created_at,queued_at)
      VALUES (?,'private',1,1)`).bind(invitationId),
    DB.prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
      VALUES ('request','owner','Name','user@example.invalid','Reason','pending',1)`),
    DB.prepare(
      `UPDATE access_requests SET status='approved',reviewed_by='admin',reviewed_at=2,issued_at=?,expires_at=?`,
    ).bind(cutoff, cutoff + 259200000),
    DB.prepare(
      `INSERT INTO activation_emails(request_id,encrypted_payload,created_at) VALUES ('request','private',1)`,
    ),
  ]);
  for (const [first, lease, due, error] of [
    [null, 0, true, null],
    [cutoff + 1, 0, true, null],
    [cutoff + 1, now + 1, false, null],
    [cutoff, now + 1, false, null],
    [cutoff, now, false, 'retry_window_elapsed'],
    [cutoff - 1, 0, false, 'retry_window_elapsed'],
  ] as const) {
    const tables = ['invitation_emails', 'activation_emails'];
    await DB.batch(
      tables.map((table) =>
        DB.prepare(`UPDATE ${table} SET first_attempt_at=?,lease_until=?,last_error=NULL`).bind(
          first,
          lease,
        ),
      ),
    );
    const events: string[] = [];
    await publishPending({
      DB,
      NOTIFICATIONS: {
        async sendBatch(messages) {
          for (const { body } of messages) events.push(body.event);
          return { metadata: { metrics: { backlogBytes: 0, backlogCount: 0 } } };
        },
      },
    });
    assert.deepEqual(events, due ? ['invitation', 'activation'] : []);
    for (const table of tables)
      assert.equal(await DB.prepare(`SELECT last_error FROM ${table}`).first('last_error'), error);
  }
});
