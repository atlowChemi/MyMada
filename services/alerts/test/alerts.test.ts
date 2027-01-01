import assert from 'node:assert/strict';
import { generateKeyPairSync } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { test, type TestContext } from 'node:test';
import { URL } from 'node:url';
import { Miniflare } from 'miniflare';
import { batch } from 'reylo';
import { migrationStatements } from '@mymada/db/migrations';
import {
  dueIncidents,
  openIncidents,
  periodCounts,
  pruneIncidents,
  pruneOccurrences,
  viewers,
  installations,
  enqueueDelivery,
  pruneDeliveries,
  claimDeliveries,
  saveDelivery,
} from '@mymada/db/alerts';
import { dispatch } from '../src/delivery.ts';
import { fanout } from '../src/fanout.ts';
import { report, snapshot } from '../src/reports.ts';
import { resolveTarget } from '../src/recipients.ts';
import type { Notification } from '@mymada/notification-types';
import { checkQueues } from '../provision.ts';
import { persist } from '../src/index.ts';

await test('only consume the existing DLQ and refuse competing consumers or loops', async () => {
  const main = 'mymada-notifications-production';
  const dlq = `${main}-dlq`;
  const consumers: {
    script: string;
    settings: { max_retries: number };
    dead_letter_queue?: string;
  }[] = [];
  const request: typeof fetch = async (url, options) => {
    assert.equal(options?.method, undefined);
    assert.equal(typeof url, 'string');
    const queue_name = new URL(url as string).searchParams.get('queue_name');
    return Response.json({
      success: true,
      result: [
        {
          queue_name,
          settings: {},
          consumers:
            queue_name === main
              ? [{ script: main, dead_letter_queue: dlq, settings: { max_retries: 3 } }]
              : consumers,
        },
      ],
    });
  };
  await checkQueues('test', 'test', 'check', request);
  await assert.rejects(checkQueues('test', 'test', 'verify', request));
  const consumer = { script: 'mymada-alerts-production', settings: { max_retries: 100 } };
  consumers.push(consumer);
  await checkQueues('test', 'test', 'verify', request);
  consumers.push(consumer);
  await assert.rejects(checkQueues('test', 'test', 'check', request));
  consumers.splice(0, 2, { ...consumer, dead_letter_queue: main });
  await assert.rejects(checkQueues('test', 'test', 'check', request));
});

async function database(t: TestContext, binding: { type: 'd1'; name: string }) {
  const mf = new Miniflare({
    workers: [
      {
        config: {
          name: 'local-fixture',
          compatibilityDate: '2026-12-08',
          env: { DB: binding },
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

await test('48-hour counts survive resends and cleanup, with distinct quiet and incomplete windows', async (t) => {
  const DB = await database(t, { type: 'd1', name: 'periods' });
  const start = Date.UTC(2028, 0, 31);
  const period = 172_800_000;
  const end = start + period;
  const counts = (from: number, now = from + period) => periodCounts.run(DB, { start: from, now });
  assert.ok(await DB.prepare('SELECT started_at FROM alert_report_clock').first('started_at'));
  await DB.prepare('UPDATE alert_report_clock SET started_at=?1,cleanup_at=?1')
    .bind(start - 1)
    .run();
  assert.equal(await counts(start - period), null);
  assert.equal(await counts(start, end - 1), null);
  assert.equal(await counts(start + 1), null);
  const quiet = {
    email: 0,
    email_retries: 0,
    fcm: 0,
    fcm_retries: 0,
    stale_removed: 0,
    email_failures: 0,
    fcm_failures: 0,
    other_failures: 0,
    dlq: 0,
    resolved: 0,
    dismissed: 0,
  };
  assert.deepEqual(await counts(end + period), quiet);
  await DB.prepare('UPDATE alert_report_clock SET cleanup_at=?')
    .bind(start + 1)
    .run();
  assert.deepEqual(await counts(start), { ...quiet, stale_removed: null });
  await DB.prepare('UPDATE alert_report_clock SET cleanup_at=?').bind(start).run();
  await DB.batch([
    DB.prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
      VALUES ('job','owner','Test','user@example.invalid','Test','pending',1)`),
    DB.prepare(
      "INSERT INTO activation_emails(request_id,encrypted_payload,created_at) VALUES('job','private',1)",
    ),
    DB.prepare("UPDATE activation_emails SET attempts=2,sent_at=?,provider_id='first'").bind(start),
    DB.prepare('UPDATE activation_emails SET sent_at=sent_at'),
    DB.prepare(
      'UPDATE activation_emails SET sent_at=NULL,provider_id=NULL,resend_count=1,attempts=0',
    ),
    DB.prepare("UPDATE activation_emails SET attempts=1,sent_at=?,provider_id='second'").bind(end),
    DB.prepare(
      "INSERT INTO activation_notifications(request_id,installation_id) VALUES('job','phone')",
    ),
    DB.prepare(
      "UPDATE activation_notifications SET completed_at=?,outcome='accepted',attempts=1",
    ).bind(end - 1),
    DB.prepare(`INSERT INTO chat_notifications(message_id,installation_id,owner_uid)
      VALUES('a','phone','owner'),('b','phone','owner'),('c','phone','owner')`),
    DB.prepare(`UPDATE chat_notifications SET completed_at=?,attempts=3,
      outcome=CASE message_id WHEN 'a' THEN 'accepted' WHEN 'c' THEN 'unregistered_removed' ELSE 'target_unavailable' END`).bind(
      end - 1,
    ),
    DB.prepare('DELETE FROM chat_notifications'),
  ]);
  const failure = {
    environment: 'development',
    source: 'provider',
    reason: 'exhausted',
    deliveryId: crypto.randomUUID(),
    body: { type: 'email', event: 'activation', requestId: crypto.randomUUID() },
    attempts: 3,
    occurredAt: end - 1,
  } as const;
  await persist(DB, failure);
  await persist(DB, failure);
  await persist(DB, { ...failure, source: 'dlq', occurredAt: end });
  await DB.prepare("UPDATE alert_incidents SET state='resolved',resolved_at=?,notify_at=NULL")
    .bind(end)
    .run();
  await persist(DB, {
    ...failure,
    deliveryId: crypto.randomUUID(),
    body: {
      type: 'fcm',
      event: 'chat_message',
      messageId: crypto.randomUUID(),
      installationId: crypto.randomUUID(),
    },
  });
  await DB.prepare(
    "UPDATE alert_incidents SET state='dismissed',resolved_at=?,notify_at=NULL WHERE state='open'",
  )
    .bind(end)
    .run();
  await pruneOccurrences.run(DB, { cutoff: end });
  await pruneIncidents.run(DB, { cutoff: end });
  assert.deepEqual(await counts(start), {
    ...quiet,
    email: 1,
    email_retries: 1,
    fcm: 2,
    fcm_retries: 1,
    stale_removed: 1,
    email_failures: 1,
    fcm_failures: 1,
  });
  assert.deepEqual(await counts(end), { ...quiet, email: 1, dlq: 1, resolved: 1, dismissed: 1 });
  await DB.prepare('DELETE FROM alert_report_clock').run();
  assert.equal(await counts(end), null);
});

await test('alert recipients use live accounts, grants and owned Admin installations', async (t) => {
  const DB = await database(t, { type: 'd1', name: 'recipients' });
  const env = { DB, FIREBASE_PROJECT_ID: 'demo', FIREBASE_SERVICE_ACCOUNT: '' };
  const uid = 'viewer';
  const installation = crypto.randomUUID();
  const phone = crypto.randomUUID();
  const email = { uid, channel: 'email' } as const;
  const push = { uid, channel: 'fcm', installation } as const;
  const user = { uid, disabled: false, emailVerified: true, email: 'A+Tag@Example.INVALID' };
  const lookup = async () => user;
  await DB.batch([
    DB.prepare(
      `INSERT INTO users(firebase_uid,email) VALUES ('viewer','profile@example.invalid'),('other',NULL)`,
    ),
    DB.prepare(
      `INSERT INTO users(state,invited_email) VALUES ('pending','pending@example.invalid')`,
    ),
    DB.prepare(`INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at,app)
      VALUES ('viewer',?,'private',1,'admin'),('viewer',?,'phone',1,'mymada')`).bind(
      installation,
      phone,
    ),
  ]);
  assert.deepEqual(await viewers.run(DB, { after: '' }), []);
  assert.equal(await resolveTarget(env, email, lookup), null);
  await DB.prepare("INSERT INTO user_permissions VALUES ('viewer','alert:view')").run();
  assert.deepEqual(await viewers.run(DB, { after: '' }), [{ user_uid: uid }]);
  assert.deepEqual(await viewers.run(DB, { after: uid }), []);
  assert.deepEqual(await installations.run(DB, { uid, after: '' }), [
    { installation_id: installation },
  ]);
  assert.equal(await resolveTarget(env, { ...push, installation: phone }, lookup), null);
  const mail = await resolveTarget(env, email, lookup);
  assert.equal(mail?.destination, 'A+Tag@example.invalid');
  await DB.prepare("INSERT INTO user_permissions VALUES ('other','alert:view')").run();
  const duplicate = await resolveTarget(env, { ...email, uid: 'other' }, async () => ({
    ...user,
    uid: 'other',
    email: 'A+Tag@example.invalid',
  }));
  assert.equal(duplicate?.destinationKey, mail!.destinationKey);
  const device = await resolveTarget(env, push, lookup);
  assert.equal(device?.destination, 'private');
  user.email = 'changed@example.invalid';
  assert.equal(
    await resolveTarget(env, { ...email, destinationKey: mail!.destinationKey }, lookup),
    null,
  );
  user.emailVerified = false;
  assert.equal(await resolveTarget(env, email, lookup), null);
  await DB.prepare("UPDATE user_devices SET fcm_token='rotated' WHERE app='admin'").run();
  assert.equal(
    (await resolveTarget(env, { ...push, destinationKey: device!.destinationKey }, lookup))
      ?.destination,
    'rotated',
  );
  assert.equal(await resolveTarget(env, push, async () => ({ ...user, disabled: true })), null);
  assert.equal(await resolveTarget(env, push, async () => ({ ...user, uid: 'other' })), null);
  assert.equal(
    await resolveTarget(env, push, async () => {
      throw Object.assign(new Error('deleted'), { code: 'auth/user-not-found' });
    }),
    null,
  );
  await assert.rejects(
    resolveTarget(env, push, async () => {
      throw new Error('sensitive');
    }),
    { message: 'Alert account lookup unavailable' },
  );
  await DB.prepare("UPDATE user_devices SET user_uid='other' WHERE app='admin'").run();
  assert.equal(await resolveTarget(env, push, lookup), null);
  user.emailVerified = true;
  assert.ok(await resolveTarget(env, email, lookup));
  assert.equal(
    await resolveTarget(env, email, async () => {
      await DB.prepare("DELETE FROM user_permissions WHERE permission='alert:view'").run();
      return user;
    }),
    null,
  );
});

await test('grouped incidents survive empty audiences, failed commits and overlapping pages', async (t) => {
  const DB = await database(t, { type: 'd1', name: 'fanout' });
  const env = { DB, FIREBASE_PROJECT_ID: 'demo', FIREBASE_SERVICE_ACCOUNT: '' };
  const now = Date.now();
  t.mock.timers.enable({ apis: ['Date'], now });
  const lookup = async (uid: string) => ({
    uid,
    disabled: false,
    emailVerified: true,
    email: `${uid}@example.invalid`,
  });
  for (let i = 0; i < 3; i++)
    await persist(DB, {
      environment: 'development',
      source: 'dlq',
      deliveryId: crypto.randomUUID(),
      attempts: 1,
      occurredAt: now,
      body: { type: 'email', event: 'activation', requestId: crypto.randomUUID() },
    });
  const run = () => fanout(env, lookup);
  await run();
  assert.deepEqual(
    await DB.prepare(
      'SELECT json_array_length(members) n,no_recipients,due_at FROM alert_fanout',
    ).first(),
    { n: 3, no_recipients: 1, due_at: now + 3_600_000 },
  );
  assert.equal(
    await DB.prepare('SELECT count(*) n FROM alert_incidents WHERE notify_at IS NOT NULL').first(
      'n',
    ),
    0,
  );
  await DB.batch([
    DB.prepare("INSERT INTO users(firebase_uid) VALUES ('a'),('b'),('c'),('d'),('e')"),
    DB.prepare("INSERT INTO user_permissions SELECT firebase_uid,'alert:view' FROM users"),
    DB.prepare(`WITH RECURSIVE ids(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM ids WHERE i<26)
      INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at,app)
      SELECT 'a',printf('%036d',i),'token-'||i,1,'admin' FROM ids`),
  ]);
  await run();
  const count = () => DB.prepare('SELECT count(*) n FROM alert_deliveries').first('n');
  assert.equal(await count(), 0);
  t.mock.timers.tick(3_600_000);
  await DB.prepare(`CREATE TRIGGER fail_page BEFORE UPDATE ON alert_fanout
    BEGIN SELECT RAISE(ABORT,'page failed'); END`).run();
  await assert.rejects(run(), /page failed/);
  assert.equal(await count(), 0);
  await DB.prepare('DROP TRIGGER fail_page').run();
  await run();
  assert.equal(await count(), 26);
  await fanout(env, async (uid) => {
    if (uid === 'b') throw new Error('Firebase unavailable');
    return lookup(uid);
  });
  assert.equal(await count(), 29);
  await run();
  assert.equal(await count(), 29);
  t.mock.timers.tick(3_600_000);
  await Promise.all([run(), run()]);
  await run();
  assert.equal(await count(), 31);
  assert.deepEqual(await DB.prepare('SELECT no_recipients,due_at FROM alert_fanout').first(), {
    no_recipients: 0,
    due_at: null,
  });
  assert.doesNotMatch(
    JSON.stringify((await DB.prepare('SELECT * FROM alert_deliveries').all()).results),
    /token-|@example/,
  );
});

async function deliveryFixture(DB: D1Database) {
  const env = {
    DB,
    FIREBASE_PROJECT_ID: 'demo',
    RESEND_API_KEY: 'test',
    FIREBASE_SERVICE_ACCOUNT: JSON.stringify({
      client_email: 'mock@example.invalid',
      private_key: generateKeyPairSync('rsa', { modulusLength: 2048 }).privateKey.export({
        format: 'pem',
        type: 'pkcs8',
      }),
    }),
  };
  const uid = 'viewer';
  const installation = crypto.randomUUID();
  const lookup = async () => ({
    uid,
    email: 'private@example.invalid',
    emailVerified: true,
    disabled: false,
  });
  await DB.batch([
    DB.prepare("INSERT INTO users(firebase_uid) VALUES ('viewer')"),
    DB.prepare("INSERT INTO user_permissions VALUES ('viewer','alert:view')"),
    DB.prepare(`INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at,app)
      VALUES ('viewer',?,'private-token',1,'admin')`).bind(installation),
  ]);
  return { env, uid, installation, lookup };
}

await test('scheduled reports freeze completed UTC windows and catch up once', async (t) => {
  const DB = await database(t, { type: 'd1', name: 'reports' });
  const period = 172_800_000;
  const start = Date.UTC(2028, 0, 31);
  const end = start + period;
  t.mock.timers.enable({ apis: ['Date'], now: end - 1 });
  await DB.prepare('UPDATE alert_report_clock SET started_at=?1,cleanup_at=?1')
    .bind(start + 1)
    .run();
  const latest = () =>
    DB.prepare('SELECT id FROM alert_reports ORDER BY end_at DESC LIMIT 1').first<string>('id');
  await snapshot(DB);
  assert.equal(await latest(), null);
  t.mock.timers.tick(1);
  await Promise.all([snapshot(DB), snapshot(DB)]);
  const first = (await latest())!;
  assert.equal(await DB.prepare('SELECT count(*) n FROM alert_fanout').first('n'), 1);
  const initial = (await report(DB, first))!;
  assert.equal(initial.severity, 'unavailable');
  assert.match(initial.text, /Period counts unavailable/);
  assert.doesNotMatch(initial.text, /successful retries: 0/);
  assert.ok(initial.text.includes('[2028-01-31T00:00:00.000Z, 2028-02-02T00:00:00.000Z)'));
  assert.match(initial.text, /Next report expected: 2028-02-04T00:00:00.000Z/);

  const { env, lookup } = await deliveryFixture(DB);
  const emails: string[] = [];
  const hints: unknown[] = [];
  const send = async () => {
    await fanout(env, lookup);
    await dispatch(env, (id) => report(DB, id), {
      lookup,
      request: async (url, init) => {
        const address = url instanceof Request ? url.url : url.toString();
        if (address.includes('oauth2.googleapis.com'))
          return Response.json({ access_token: 'mock', expires_in: 3600 });
        if (address.includes('resend.com')) {
          emails.push(init!.body as string);
          return emails.length === 1
            ? new Response(null, { status: 503 })
            : Response.json({ id: 'accepted' });
        }
        hints.push(JSON.parse(init!.body as string).message.data);
        return Response.json({ name: 'accepted' });
      },
    });
  };
  await send();
  t.mock.timers.tick(60_000);
  await snapshot(DB);
  await send();
  assert.equal(emails.length, 2);
  assert.equal(emails[0], emails[1]);
  assert.equal(JSON.parse(emails[0]!).text, initial.text);
  assert.equal(hints.length, 1);
  assert.partialDeepStrictEqual(hints[0], {
    reference: first,
    event: 'admin_alert_status',
    severity: 'unavailable',
  });
  t.mock.timers.tick(period);
  await snapshot(DB);
  const second = (await latest())!;
  assert.notEqual(second, first);
  const quiet = (await report(DB, second))!;
  assert.equal(quiet.severity, 'healthy');
  assert.match(quiet.text, /Stale FCM tokens removed .*: 0/);
  assert.match(quiet.text, /FCM accepted .*: 0; successful retries: 0/);
  assert.match(quiet.text, /prior report 2028-02-02T00:01:00.000Z/);
  await send();
  assert.equal(emails.length, 3);
  assert.equal(hints.length, 2);
  await DB.prepare(
    'INSERT INTO alert_periods(start_at,email,email_retries,dlq,resolved) VALUES(?,4,2,1,1)',
  )
    .bind(end + period)
    .run();
  t.mock.timers.tick(period);
  await snapshot(DB);
  const attention = (await report(DB, (await latest())!))!;
  assert.equal(attention.severity, 'attention');
  assert.match(attention.text, /Resend accepted .*: 4; successful retries: 2/);
  assert.match(attention.text, /DLQ observed: 1; resolved: 1/);
  // A late audience page must not send a stale report after the next boundary.
  t.mock.timers.tick(period - 120_000);
  await fanout(env, lookup);
  t.mock.timers.tick(60_000);
  await send();
  assert.equal(emails.length, 3);
  assert.equal(hints.length, 2);
  await persist(DB, {
    environment: 'development',
    source: 'dlq',
    body: { secret: 'private' },
    deliveryId: crypto.randomUUID(),
    attempts: 1,
    occurredAt: Date.now(),
  });
  await DB.prepare(
    "UPDATE alert_channel_health SET outage_id=?,failure='configuration',failed_at=? WHERE channel='email'",
  )
    .bind(crypto.randomUUID(), Date.now())
    .run();
  t.mock.timers.tick(period * 2);
  await snapshot(DB);
  await snapshot(DB);
  assert.equal(await DB.prepare('SELECT count(*) n FROM alert_reports').first('n'), 4);
  const late = (await report(DB, (await latest())!))!;
  assert.equal(late.severity, 'critical');
  assert.match(late.text, /Earlier windows skipped: 2/);
  assert.match(late.text, /Open incidents .*: 1/);
  assert.match(late.text, /email: outage/);
  assert.doesNotMatch(late.text, /private|@example|viewer/);
  assert.deepEqual(await report(DB, first), initial);
});

await test('delivery leases isolate channels, deduplicate and stop retries without a queue', async (t) => {
  const DB = await database(t, { type: 'd1', name: 'delivery' });
  const { env, uid, installation, lookup } = await deliveryFixture(DB);
  const now = Date.now();
  t.mock.timers.enable({ apis: ['Date'], now });
  const email = await resolveTarget(env, { uid, channel: 'email' }, lookup);
  const push = await resolveTarget(env, { uid, channel: 'fcm', installation }, lookup);
  const event = crypto.randomUUID();
  const enqueue = (channel: 'email' | 'fcm', ref: string = event, kind = 'report') =>
    enqueueDelivery.bindParams({
      id: crypto.randomUUID(),
      event: ref,
      kind,
      uid,
      channel,
      now: Date.now(),
      installation: channel === 'email' ? null : installation,
      key: channel === 'email' ? email!.destinationKey : push!.destinationKey,
    });
  await batch(DB, [enqueue('email'), enqueue('email'), enqueue('fcm')]);
  const sent: string[] = [];
  const emails: string[] = [];
  const pushes: { token: string; data: Record<string, string>; android: Record<string, string> }[] =
    [];
  let failing: 'email' | 'fcm' = 'fcm';
  const request: typeof fetch = async (url, init) => {
    const address = url instanceof Request ? url.url : url.toString();
    if (address === 'https://oauth2.googleapis.com/token')
      return Response.json({ access_token: 'mock', expires_in: 3600 });
    assert.equal(init?.redirect, 'manual');
    assert.ok(init?.signal);
    if (address === 'https://api.resend.com/emails') {
      const key = new Headers(init.headers).get('idempotency-key');
      assert.match(key!, /^alert\//);
      sent.push(`email/${key!.slice(6)}`);
      emails.push(init.body as string);
      if (failing === 'email') return new Response('sensitive', { status: 503 });
      return Response.json({ id: 'accepted' });
    }
    assert.equal(address, 'https://fcm.googleapis.com/v1/projects/demo/messages:send');
    const { message } = JSON.parse(init.body as string);
    pushes.push(message);
    sent.push(`push/${message.data.delivery_id}`);
    if (failing === 'fcm') throw new Error('private-token');
    return Response.json({ name: 'accepted' });
  };
  const run = () =>
    dispatch(env, async () => ({ severity: 'healthy', text: 'Frozen report' }), {
      lookup,
      request,
    });
  await Promise.all([run(), run()]);
  await run();
  assert.equal(sent.length, 2);
  for (let i = 0; i < 6; i++) {
    t.mock.timers.tick(60_000 * 2 ** i);
    await run();
  }
  assert.equal(sent.filter((id) => id.startsWith('email/')).length, 1);
  assert.equal(sent.filter((id) => id.startsWith('push/')).length, 6);
  assert.equal(new Set(sent).size, 2);
  assert.deepEqual(JSON.parse(emails[0]!).to, ['private@example.invalid']);
  assert.equal(JSON.parse(emails[0]!).text, 'Frozen report');
  assert.deepEqual(pushes[0], {
    token: 'private-token',
    android: { ttl: '3600s', priority: 'NORMAL', collapse_key: 'admin_alert_status' },
    data: {
      event: 'admin_alert_status',
      reference: event,
      delivery_id: pushes[0]!.data.delivery_id,
      severity: 'healthy',
      destination: 'alerts',
    },
  });
  const rows = (await DB.prepare('SELECT * FROM alert_deliveries ORDER BY channel').all()).results;
  assert.deepEqual(
    rows.map((r) => [r.channel, r.outcome, r.attempts, r.due_at]),
    [
      ['email', 'accepted', 1, null],
      ['fcm', 'ambiguous', 6, null],
    ],
  );
  assert.doesNotMatch(JSON.stringify(rows), /private/);
  assert.deepEqual(
    (
      await DB.prepare(
        'SELECT channel,accepted_at,report_at,failure,outage_id FROM alert_channel_health ORDER BY channel',
      ).all()
    ).results,
    [
      { channel: 'email', accepted_at: now, report_at: now, failure: null, outage_id: null },
      { channel: 'fcm', accepted_at: null, report_at: null, failure: 'ambiguous', outage_id: null },
    ],
  );
  assert.equal(await DB.prepare('SELECT count(*) n FROM alert_incidents').first('n'), 0);

  const second = crypto.randomUUID();
  await batch(DB, [enqueue('email', second)]);
  const [abandoned] = await claimDeliveries.run(DB, {
    channel: 'email',
    lease: 'old',
    now: Date.now(),
    until: Date.now() + 90_000,
  });
  await run();
  assert.equal(sent.length, 7);
  t.mock.timers.tick(90_000);
  await run();
  assert.equal(sent.at(-1), `email/${abandoned!.id}`);
  await saveDelivery.run(DB, {
    id: abandoned!.id,
    lease: 'old',
    outcome: 'temporary',
    now: Date.now(),
    next: Date.now(),
  });
  await run();
  assert.equal(sent.length, 8);
  await batch(DB, [enqueue('fcm', crypto.randomUUID())]);
  await DB.prepare("DELETE FROM user_permissions WHERE permission='alert:view'").run();
  await run();
  assert.equal(sent.length, 8);
  assert.equal(
    await DB.prepare("SELECT count(*) n FROM alert_deliveries WHERE outcome='ineligible'").first(
      'n',
    ),
    1,
  );
  await pruneDeliveries.run(DB, { cutoff: now });
  assert.equal(await DB.prepare('SELECT count(*) n FROM alert_deliveries').first('n'), 3);

  await DB.prepare("INSERT INTO user_permissions VALUES ('viewer','alert:view')").run();
  await persist(DB, {
    environment: 'development',
    source: 'dlq',
    deliveryId: crypto.randomUUID(),
    attempts: 1,
    occurredAt: Date.now(),
    body: { type: 'email', event: 'activation', requestId: crypto.randomUUID() },
  });
  const incident = await DB.prepare('SELECT id FROM alert_incidents').first<string>('id');
  await batch(DB, [enqueue('email', incident!, 'incident')]);
  await DB.prepare("UPDATE alert_incidents SET state='resolved',resolved_at=?,notify_at=NULL")
    .bind(Date.now())
    .run();
  await run();
  assert.equal(sent.length, 8);
  assert.equal(
    await DB.prepare("SELECT outcome FROM alert_deliveries WHERE kind='incident'").first('outcome'),
    'ineligible',
  );
  await batch(DB, [enqueue('email', crypto.randomUUID())]);
  t.mock.timers.tick(23 * 60 * 60_000);
  await run();
  assert.equal(sent.length, 8);
  assert.equal(
    await DB.prepare('SELECT count(*) n FROM alert_deliveries WHERE due_at IS NOT NULL').first('n'),
    0,
  );
  await t.test('a Resend outage does not block urgent Admin push', async () => {
    failing = 'email';
    await persist(DB, {
      environment: 'development',
      source: 'dlq',
      deliveryId: crypto.randomUUID(),
      attempts: 1,
      occurredAt: Date.now(),
      body: { type: 'email', event: 'activation', requestId: crypto.randomUUID() },
    });
    await fanout(env, lookup);
    const ref = await DB.prepare('SELECT id FROM alert_fanout').first<string>('id');
    await run();
    t.mock.timers.tick(60_000);
    await run();
    const rows = (
      await DB.prepare(
        'SELECT id,channel,outcome,attempts FROM alert_deliveries WHERE event_id=? ORDER BY channel',
      )
        .bind(ref)
        .all()
    ).results;
    assert.deepEqual(
      rows.map((row) => [row.channel, row.outcome, row.attempts]),
      [
        ['email', 'temporary', 2],
        ['fcm', 'accepted', 1],
      ],
    );
    assert.equal(emails.at(-1), emails.at(-2));
    assert.equal(sent.filter((key) => key === `email/${String(rows[0]!.id)}`).length, 2);
    assert.deepEqual(pushes.at(-1)?.data, {
      event: 'admin_alert_incident',
      reference: ref,
      delivery_id: rows[1]!.id,
      severity: 'critical',
      destination: 'alerts',
    });
    assert.equal(pushes.at(-1)?.android.priority, 'HIGH');
    assert.equal(pushes.at(-1)?.android.collapse_key, 'admin_alert_incident');
  });

  await t.test(
    'only terminal outages page the opposite channel and failed notices cannot recurse',
    async () => {
      const notices = () =>
        DB.prepare('SELECT count(*) n FROM alert_fanout WHERE failed_channel IS NOT NULL').first(
          'n',
        );
      assert.equal(await notices(), 0);
      for (let i = 1; i <= 4; i++) {
        t.mock.timers.tick(60_000 * 2 ** i);
        await run();
      }
      assert.equal(await notices(), 1);
      await fanout(env, lookup);
      assert.deepEqual(
        (await DB.prepare("SELECT channel FROM alert_deliveries WHERE kind='outage'").all())
          .results,
        [{ channel: 'fcm' }],
      );
      const rejected = () =>
        dispatch(env, async () => ({ severity: 'attention', text: 'Frozen report' }), {
          lookup,
          request: async (url, init) =>
            (url instanceof Request ? url.url : url.toString()).includes('oauth2.googleapis.com')
              ? request(url, init)
              : new Response(null, { status: 401 }),
        });
      await rejected();
      assert.deepEqual(
        await DB.prepare(
          "SELECT failure,outage_id FROM alert_channel_health WHERE channel='fcm'",
        ).first(),
        { failure: 'configuration', outage_id: null },
      );
      assert.equal(await notices(), 1);
      await batch(DB, [
        enqueue('email', crypto.randomUUID()),
        enqueue('fcm', crypto.randomUUID()),
        enqueue('fcm', crypto.randomUUID()),
      ]);
      await Promise.all([rejected(), rejected()]);
      assert.equal(await notices(), 2);
      await fanout(env, lookup);
      assert.equal(
        await DB.prepare(
          "SELECT count(*) n FROM alert_deliveries WHERE kind='outage' AND channel='email'",
        ).first('n'),
        1,
      );
      failing = 'fcm';
      await run();
      assert.match(JSON.parse(emails.at(-1)!).text, /alert channel is unavailable/);
      assert.equal(
        await DB.prepare("SELECT outage_id FROM alert_channel_health WHERE channel='email'").first(
          'outage_id',
        ),
        null,
      );
      await batch(DB, [enqueue('email', crypto.randomUUID())]);
      await rejected();
      assert.equal(await notices(), 2);
      t.mock.timers.tick(86_400_000);
      await batch(DB, [enqueue('email', crypto.randomUUID())]);
      await rejected();
      assert.equal(await notices(), 3);
      await fanout(env, lookup);
      const before = pushes.length;
      await batch(DB, [enqueue('email', crypto.randomUUID())]);
      const [recovered] = await claimDeliveries.run(DB, {
        channel: 'email',
        lease: 'recovered',
        now: Date.now(),
        until: Date.now() + 90_000,
      });
      await saveDelivery.run(DB, {
        id: recovered!.id,
        lease: 'recovered',
        outcome: 'accepted',
        now: Date.now(),
        next: null,
      });
      await run();
      assert.equal(pushes.length, before);
      assert.equal(
        await DB.prepare(
          "SELECT count(*) n FROM alert_deliveries WHERE kind='outage' AND outcome='ineligible'",
        ).first('n'),
        1,
      );
    },
  );
});

await test('built DLQ consumer retains sanitized evidence, deduplicates and prunes bounded history', async (t) => {
  const output = '../.cloudflare/output/v1/workers/default';
  const config = JSON.parse(
    readFileSync(new URL(`${output}/worker.config.json`, import.meta.url), 'utf8'),
  );
  assert.equal(config.workersDev, false);
  assert.equal(config.previewUrls, false);
  assert.deepEqual(Object.keys(config.env).sort(), ['DB', 'ENVIRONMENT']);
  assert.deepEqual(config.triggers, [
    {
      type: 'queue',
      name: 'mymada-notifications-development-dlq',
      maxBatchSize: 10,
      maxRetries: 100,
      retryDelay: 900,
    },
  ]);
  const { default: worker } = await import(`${output}/bundle/${config.manifest.mainModule}`);
  assert.equal(worker.fetch, undefined);
  const DB = await database(t, config.env.DB);
  const environment = 'development';
  const day = 86_400_000;
  const now = Date.now();
  t.mock.timers.enable({ apis: ['Date'], now });
  const installationId = crypto.randomUUID();
  const requestId = crypto.randomUUID();
  const ownerUid = 'private-owner';
  const activation = { type: 'email', event: 'activation', requestId } as const;
  const jobs: Notification[] = [
    activation,
    { type: 'email', event: 'invitation', invitationId: crypto.randomUUID() },
    { type: 'fcm', event: 'activation_approved', requestId, installationId },
    { type: 'fcm', event: 'chat_message', messageId: crypto.randomUUID(), installationId },
    { type: 'fcm', event: 'activation_request', requestId, installationId, ownerUid },
    {
      type: 'fcm',
      event: 'dictionary_submission',
      suggestionId: crypto.randomUUID(),
      installationId,
      ownerUid,
    },
  ];
  const acknowledged: string[] = [];
  const retries: number[] = [];
  function message(body: unknown, id: string = crypto.randomUUID()) {
    return {
      body,
      id,
      attempts: 1,
      ack: () => acknowledged.push(id),
      retry: ({ delaySeconds }: { delaySeconds: number }) => retries.push(delaySeconds),
    };
  }
  const send = (...messages: ReturnType<typeof message>[]) =>
    worker.queue({ messages }, { DB, ENVIRONMENT: environment });
  const messages = jobs.map((job) => message(job));
  const first = messages[0]!;
  await DB.prepare(`CREATE TRIGGER inject BEFORE INSERT ON alert_occurrences
    WHEN NEW.incident_id IN (SELECT id FROM alert_incidents WHERE event='activation')
    BEGIN SELECT RAISE(ABORT,'private-error'); END`).run();
  await send(...messages);
  assert.deepEqual(retries, [60]);
  assert.deepEqual(
    acknowledged,
    messages.slice(1).map((m) => m.id),
  );
  const open = () => openIncidents.run(DB, { before: Number.MAX_SAFE_INTEGER, id: '' });
  assert.equal((await open()).length, 5);
  await DB.prepare('DROP TRIGGER inject').run();
  await assert.rejects(
    send({
      ...first,
      ack: () => {
        throw new Error('crash');
      },
    }),
    /crash/,
  );
  await Promise.all([send(first), send(first)]);
  const rows = await open();
  assert.deepEqual(rows.map((r) => r.event).sort(), jobs.map((j) => j.event).sort());
  assert.ok(rows.every((r) => r.occurrences === 1));
  assert.equal((await dueIncidents.run(DB, { now })).length, 6);
  const id = rows.find((r) => r.event === 'activation')!.id;
  await persist(DB, {
    environment,
    source: 'provider',
    body: activation,
    reason: 'exhausted',
    deliveryId: 'attempt-10',
    attempts: 10,
    occurredAt: now + 1,
  });
  assert.equal((await open()).find((r) => r.id === id)?.occurrences, 2);
  assert.equal((await dueIncidents.run(DB, { now })).length, 6);
  const secret = 'private-body@example.test';
  const malformed = [
    null,
    { type: 'other', event: secret },
    { ...activation, token: secret },
    { ...activation, requestId: secret.repeat(2000) },
    { ...jobs[3], installationId: secret },
  ];
  await send(...malformed.map((body) => message(body)));
  const unknown = (await DB.prepare("SELECT * FROM alert_incidents WHERE event='unknown'").all())
    .results;
  assert.equal(unknown.length, malformed.length);
  assert.ok(unknown.every((r) => r.job_id === null && r.installation_id === null));
  const evidence = JSON.stringify(
    (
      await DB.prepare(
        'SELECT * FROM alert_incidents JOIN alert_occurrences ON incident_id=id',
      ).all()
    ).results,
  );
  for (const privateValue of [ownerUid, secret, first.id, 'private-error'])
    assert.ok(!evidence.includes(privateValue));
  assert.ok(evidence.includes('malformed'));
  assert.ok(evidence.includes('exhausted'));
  const prune = async () => {
    const params = { cutoff: Date.now() - 30 * day };
    await batch(DB, [pruneOccurrences.bindParams(params), pruneIncidents.bindParams(params)]);
  };
  t.mock.timers.tick(31 * day);
  await prune();
  assert.equal((await open()).length, 6 + malformed.length);
  const resolved = Date.now();
  await DB.prepare(`UPDATE alert_incidents SET state=CASE WHEN event='unknown' THEN 'dismissed' ELSE 'resolved' END,
    resolved_at=?,notify_at=NULL WHERE id=? OR event='unknown'`)
    .bind(resolved, id)
    .run();
  await send(first);
  assert.equal((await open()).length, 5);
  await send(message(activation));
  assert.equal((await open()).length, 6);
  assert.notEqual((await open()).find((r) => r.event === 'activation')!.id, id);
  await DB.prepare(`WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<105)
    INSERT INTO alert_occurrences SELECT printf('%064d',i),?,'dlq','unknown',1,1 FROM n`)
    .bind(id)
    .run();
  const count = () =>
    DB.prepare('SELECT count(*) AS n FROM alert_occurrences WHERE incident_id=?')
      .bind(id)
      .first<number>('n');
  t.mock.timers.tick(30 * day - 1);
  await prune();
  assert.equal(await count(), 107);
  t.mock.timers.tick(1);
  await prune();
  assert.ok((await count())! >= 7);
  await prune();
  assert.equal(await count(), 0);
  assert.equal(
    await DB.prepare("SELECT id FROM alert_incidents WHERE state<>'open'").first(),
    null,
  );
  assert.equal((await open()).length, 6);
});
