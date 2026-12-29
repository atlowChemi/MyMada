import { fixture } from './fixture.ts';
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { activationKeys, encrypt } from '@mymada/common/activation';
import type { Notification } from '@mymada/notification-types';
import { consume } from '../src/consume.ts';

await test('mixed delivery isolates retries and rechecks current recipients', async (t) => {
  const env = await fixture(t);
  const { DB } = env;
  const installationId = crypto.randomUUID();
  const phone = crypto.randomUUID();
  const requestId = crypto.randomUUID();
  const pending = crypto.randomUUID();
  const issued = Date.now();
  const expires = issued + 259200000;
  const { aes } = await activationKeys(env.ACTIVATION_KEY);
  const payload = await encrypt(aes, requestId, { code: '1234', token: 'test-token' });
  await DB.batch([
    DB.prepare("INSERT INTO users(firebase_uid) VALUES ('admin'),('owner')"),
    DB.prepare(
      "INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at,app) VALUES ('owner',?,'owner-token',1,'mymada')",
    ).bind(phone),
    DB.prepare(
      "INSERT INTO user_permissions VALUES ('admin','codes:view'),('admin','dictionary:view')",
    ),
    DB.prepare(
      "INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at,app) VALUES ('admin',?,'current',1,'admin')",
    ).bind(installationId),
    DB.prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
      VALUES (?,'owner','Test','test@example.invalid','Test','pending',1),(?,'other','Test','a@example.invalid','Test','pending',1)`).bind(
      requestId,
      pending,
    ),
    DB.prepare(
      `UPDATE access_requests SET status='approved',reviewed_by='admin',reviewed_at=2,issued_at=?,expires_at=? WHERE id=?`,
    ).bind(issued, expires, requestId),
    DB.prepare(
      'INSERT INTO activation_emails(request_id,encrypted_payload,created_at,queued_at) VALUES (?,?,1,1)',
    ).bind(requestId, payload),
    DB.prepare(`INSERT INTO dictionary_suggestions(id,owner_id,name,definition,version,updated_at)
      VALUES ('suggestion','owner','Private','Private','v1',1)`),
  ]);
  const sends: unknown[] = [];
  const request: typeof fetch = async (url, init) => {
    const address = url instanceof Request ? url.url : url.toString();
    if (address === 'https://oauth2.googleapis.com/token')
      return Response.json({ access_token: 'mock', expires_in: 3600 });
    if (address === 'https://api.resend.com/emails') {
      sends.push(new Headers(init?.headers).get('idempotency-key'));
      return Response.json({ id: 'accepted' });
    }
    const { token, data } = JSON.parse(init?.body as string).message;
    sends.push({ token, data });
    return data.event === 'admin_activation' || data.event === 'activation_email_sent'
      ? Response.json({}, { status: 503 })
      : Response.json({ name: 'ok' });
  };
  const email = { type: 'email', event: 'activation', requestId } as const;
  const push = { type: 'fcm', installationId, ownerUid: 'admin' } as const;
  const activation = { ...push, event: 'activation_request', requestId: pending } as const;
  const dictionary = {
    ...push,
    event: 'dictionary_submission',
    suggestionId: 'suggestion',
  } as const;
  async function run(...jobs: Notification[]) {
    const results: string[] = [];
    await consume(
      jobs.map((body) => ({
        body,
        ack: () => results.push('ack'),
        retry: () => results.push('retry'),
      })),
      env,
      request,
    );
    return results;
  }
  assert.deepEqual(await run(activation, email, dictionary, email, { ...email, requestId: '' }), [
    'retry',
    'ack',
    'ack',
    'ack',
    'retry',
  ]);
  assert.deepEqual(sends, [
    { token: 'current', data: { event: 'admin_activation' } },
    `activation/${requestId}/0`,
    { token: 'current', data: { event: 'admin_dictionary' } },
  ]);
  await DB.prepare("DELETE FROM user_permissions WHERE permission='dictionary:view'").run();
  assert.deepEqual(
    await run(dictionary, { ...activation, requestId }, { ...activation, ownerUid: 'owner' }),
    ['ack', 'ack', 'ack'],
  );
  assert.equal(sends.length, 3);
  const approved = {
    type: 'fcm',
    event: 'activation_approved',
    installationId: phone,
    requestId,
  } as const;
  assert.deepEqual([...env.published], [{ body: approved }]);
  assert.deepEqual(await run(approved, approved), ['ack', 'ack']);
  assert.equal(env.published.length, 2);
  assert.deepEqual(env.published[1]!.body, approved);
  assert.ok(env.published[1]!.delaySeconds! > 0);
  assert.equal(sends.length, 4);
  assert.deepEqual(
    await DB.prepare(
      'SELECT attempts,last_error,completed_at FROM activation_notifications WHERE request_id=? AND installation_id=?',
    )
      .bind(requestId, phone)
      .first(),
    { attempts: 1, last_error: 'fcm_http_503', completed_at: null },
  );
  assert.equal(await DB.prepare('SELECT count(*) n FROM alert_incidents').first('n'), 0);
  const results: string[] = [];
  const message = {
    id: crypto.randomUUID(),
    attempts: 4,
    body: activation,
    ack: () => results.push('ack'),
    retry: () => results.push('retry'),
  };
  const wakes: unknown[] = [];
  const waking = {
    ...env,
    ALERTS: {
      async wake() {
        wakes.push(await DB.prepare('SELECT count(*) n FROM alert_occurrences').first('n'));
        throw new Error('unreachable');
      },
    },
  };
  await consume([{ ...message, attempts: 3 }], waking, request);
  assert.equal(wakes.length, 0);
  assert.equal(await DB.prepare('SELECT count(*) n FROM alert_incidents').first('n'), 0);
  await consume([message, message], waking, request);
  assert.deepEqual(wakes, [1]);
  await consume([message, { ...message, id: crypto.randomUUID() }], waking, request);
  assert.deepEqual(wakes, [1]);
  assert.deepEqual(
    await DB.prepare(`SELECT job_id,occurrences,reason,attempts FROM alert_incidents
    JOIN alert_occurrences ON incident_id=id`).first(),
    { job_id: pending, occurrences: 2, reason: 'exhausted', attempts: 4 },
  );
  await consume([{ ...message, id: crypto.randomUUID() }], env, async (url, init) => {
    if ((url instanceof Request ? url.url : url.toString()).includes('fcm.googleapis.com'))
      await DB.prepare("DELETE FROM user_permissions WHERE permission='codes:view'").run();
    return request(url, init);
  });
  assert.deepEqual(results, ['retry', 'retry', 'retry', 'retry', 'retry', 'ack']);
  assert.equal(await DB.prepare('SELECT occurrences FROM alert_incidents').first('occurrences'), 2);
  await DB.prepare('UPDATE activation_notifications SET attempts=9,next_attempt_at=0').run();
  await consume(
    [{ ...message, body: approved }],
    { ...waking, FIREBASE_SERVICE_ACCOUNT: '' },
    request,
  );
  assert.deepEqual(wakes, [1, 3]);
  assert.deepEqual(
    await DB.prepare(`SELECT reason,attempts FROM alert_incidents
    JOIN alert_occurrences ON incident_id=id WHERE job_id=?`)
      .bind(requestId)
      .first(),
    { reason: 'configuration', attempts: 10 },
  );
});

await test('chat records only current exhausted targets and never repeats a lost final submission', async (t) => {
  const env = await fixture(t);
  const { DB } = env;
  const phone = crypto.randomUUID();
  const ids = Array.from({ length: 3 }, () => crypto.randomUUID());
  await DB.batch([
    DB.prepare("INSERT INTO users(firebase_uid) VALUES ('owner'),('admin')"),
    DB.prepare(
      "INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES ('owner',?,'private',1)",
    ).bind(phone),
    DB.prepare("INSERT INTO chat_rooms(id,owner_uid,created_at) VALUES ('room','owner',1)"),
    ...ids.map((id) =>
      DB.prepare(`INSERT INTO chat_messages(id,room_id,text,sender_kind,sender_uid,sent_at)
      VALUES (?,'room','private','admin','admin',1)`).bind(id),
    ),
    DB.prepare('UPDATE chat_notifications SET attempts=9'),
  ]);
  let calls = 0;
  const request: typeof fetch = async (url) => {
    if ((url instanceof Request ? url.url : url.toString()).includes('oauth2.googleapis.com'))
      return Response.json({ access_token: 'mock', expires_in: 3600 });
    calls++;
    if (calls === 2) await DB.prepare("UPDATE user_devices SET fcm_token='changed'").run();
    return Response.json({}, { status: 403 });
  };
  const results: string[] = [];
  const run = (messageId: string, attempts = 1) =>
    consume(
      [
        {
          attempts,
          body: { type: 'fcm', event: 'chat_message', messageId, installationId: phone },
          ack: () => results.push('ack'),
          retry: () => results.push('retry'),
        },
      ],
      env,
      request,
    );
  await run(ids[0]!);
  await run(ids[1]!);
  await DB.prepare(`CREATE TRIGGER fail_capture BEFORE INSERT ON alert_occurrences
    BEGIN SELECT RAISE(ABORT,'storage unavailable'); END`).run();
  await run(ids[2]!);
  await DB.prepare('DROP TRIGGER fail_capture').run();
  await run(ids[2]!, 2);
  assert.equal(calls, 3);
  assert.deepEqual(results, ['ack', 'ack', 'retry', 'retry']);
  assert.deepEqual(
    (
      await DB.prepare(`SELECT job_id,reason,attempts FROM alert_incidents
    JOIN alert_occurrences ON incident_id=id`).all()
    ).results,
    [{ job_id: ids[0], reason: 'configuration', attempts: 10 }],
  );
});
