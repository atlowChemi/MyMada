import assert from 'node:assert/strict';
import { test, type TestContext } from 'node:test';
import type { Email } from '@mymada/notification-types';
import { activationKeys, encrypt, decrypt, emailMessage } from '@mymada/common/activation';
import { email as handleEmail } from '../src/email.ts';
import { push } from '../src/push.ts';
import { consume } from '../src/consume.ts';
import { fixture } from './fixture.ts';

async function seedInvitation(t: TestContext) {
  const env = await fixture(t);
  const { DB } = env;
  const { aes } = await activationKeys(env.ACTIVATION_KEY);
  const id = crypto.randomUUID();
  const payload = (message: string) =>
    encrypt(aes, id, { code: '', token: crypto.randomUUID(), message });
  await DB.batch([
    DB.prepare("INSERT INTO users(firebase_uid) VALUES ('inviter')"),
    DB.prepare(`INSERT INTO admin_invitations(id,email,inviter_uid,inviter_auth_time,permissions,token_verifier,created_at,expires_at,revision)
      VALUES (?,'invite@example.invalid','inviter',1,'[]',?,1,?,'revision')`).bind(
      id,
      'a'.repeat(64),
      Date.now() + 60000,
    ),
    DB.prepare(
      'INSERT INTO invitation_emails(request_id,encrypted_payload,created_at,queued_at) VALUES (?,?,1,1)',
    ).bind(id, await payload('original')),
  ]);
  return { env, id, payload };
}

async function checkRetryClaims(
  t: TestContext,
  env: Awaited<ReturnType<typeof fixture>>,
  job: Email,
) {
  const now = Date.now();
  t.mock.method(Date, 'now', () => now);
  const cutoff = now - 82_800_000; // 23 hours
  const id = job.event === 'invitation' ? job.invitationId : job.requestId;
  const table = `${job.event}_emails`;
  for (const [first, lease, expected] of [
    [null, 0, 1],
    [cutoff + 1, now + 1, 0],
    [cutoff + 1, now, 1],
    [cutoff, 0, 0],
    [cutoff - 1, 0, 0],
  ] as const) {
    await env.DB.prepare(
      `UPDATE ${table} SET first_attempt_at=?,lease_until=?,next_attempt_at=0,attempts=0 WHERE request_id=?`,
    )
      .bind(first, lease, id)
      .run();
    let calls = 0;
    await handleEmail(env, job, async () => {
      calls++;
      return new Response(null, { status: 503 });
    });
    assert.equal(calls, expected);
    assert.equal(
      await env.DB.prepare(`SELECT attempts FROM ${table} WHERE request_id=?`)
        .bind(id)
        .first('attempts'),
      expected,
    );
  }
}

await test('missing email settings wake only for due jobs after transport exhaustion', async (t) => {
  const { env, id } = await seedInvitation(t);
  const { DB } = env;
  const results: string[] = [];
  const message = {
    id: crypto.randomUUID(),
    attempts: 4,
    body: { type: 'email', event: 'invitation', invitationId: id } as const,
    ack: () => results.push('ack'),
    retry: () => results.push('retry'),
  };
  const missing = {
    ...env,
    RESEND_API_KEY: undefined,
    ALERTS: {
      async wake() {
        results.push('wake');
      },
    },
  };
  const noSend: typeof fetch = async () => assert.fail('missing credentials');
  await consume([{ ...message, attempts: 3 }], missing, noSend);
  await DB.prepare('UPDATE invitation_emails SET lease_until=?')
    .bind(Date.now() + 60_000)
    .run();
  await consume([message], missing, noSend);
  assert.deepEqual(results, ['retry', 'ack']);
  await DB.prepare('UPDATE invitation_emails SET lease_until=0').run();
  await consume([message, message], missing, noSend);
  assert.deepEqual(results, ['retry', 'ack', 'ack', 'ack', 'wake']);
  assert.deepEqual(
    await DB.prepare('SELECT attempts,first_attempt_at,sent_at FROM invitation_emails').first(),
    { attempts: 0, first_attempt_at: null, sent_at: null },
  );
  await consume([message], env, async () => Response.json({ id: 'accepted' }));
  await consume([{ ...message, id: crypto.randomUUID() }], missing, noSend);
  assert.deepEqual(
    await DB.prepare(
      'SELECT reason,occurrences FROM alert_incidents JOIN alert_occurrences ON incident_id=id',
    ).first(),
    { reason: 'configuration', occurrences: 1 },
  );
  assert.equal(
    await DB.prepare('SELECT provider_id FROM invitation_emails').first('provider_id'),
    'accepted',
  );
});

await test('invitation claims stop at exactly 23 hours', async (t) => {
  const { env, id } = await seedInvitation(t);
  await checkRetryClaims(t, env, { type: 'email', event: 'invitation', invitationId: id });
});

await test('provider retry waits for Retry-After and preserves the job on queue failure', async (t) => {
  const { env, id } = await seedInvitation(t);
  const now = Date.now();
  t.mock.method(Date, 'now', () => now);
  const body = { type: 'email', event: 'invitation', invitationId: id } as const;
  const results: unknown[] = [];
  const message = {
    body,
    ack: () => results.push('ack'),
    retry: (options?: QueueRetryOptions) => results.push(options),
  };
  const request = async () =>
    new Response(null, { status: 429, headers: { 'retry-after': '600' } });
  await env.DB.prepare('UPDATE admin_invitations SET expires_at=?')
    .bind(now + 3_600_000)
    .run();
  await consume([message], env, request);
  assert.deepEqual([...env.published], [{ body, delaySeconds: 600 }]);
  await env.DB.prepare('UPDATE invitation_emails SET next_attempt_at=0').run();
  env.NOTIFICATIONS.sendBatch = async () => {
    throw new Error('Queue unavailable');
  };
  await consume([message], env, request);
  assert.deepEqual(results, ['ack', { delaySeconds: 600 }]);
  assert.equal(await env.DB.prepare('SELECT count(*) n FROM alert_incidents').first('n'), 0);
  await env.DB.prepare('UPDATE invitation_emails SET next_attempt_at=0').run();
  const wakes: unknown[] = [];
  await consume(
    [message],
    {
      ...env,
      ALERTS: {
        async wake() {
          wakes.push(results.at(-1));
          throw new Error('unreachable');
        },
      },
    },
    async () => new Response(null, { status: 422 }),
  );
  assert.deepEqual(wakes, ['ack']);
  assert.equal(results.at(-1), 'ack');
  assert.deepEqual(
    await env.DB.prepare(`SELECT event,job_id,source,reason,attempts FROM alert_incidents
    JOIN alert_occurrences ON incident_id=id`).first(),
    {
      event: 'invitation',
      job_id: id,
      source: 'provider',
      reason: 'permanent',
      attempts: 3,
    },
  );
});

await test('a revoked invitation or lost lease cannot record a terminal failure', async (t) => {
  const { env, id } = await seedInvitation(t);
  const job = { type: 'email', event: 'invitation', invitationId: id } as const;
  for (const sql of [
    "UPDATE invitation_emails SET lease_id='replacement', lease_until=0",
    'UPDATE admin_invitations SET revoked_at=1',
  ]) {
    await handleEmail(env, job, async () => {
      await env.DB.prepare(sql).run();
      return new Response(null, { status: 400 });
    });
  }
  assert.equal(await env.DB.prepare('SELECT attempts FROM invitation_emails').first('attempts'), 2);
  assert.equal(await env.DB.prepare('SELECT count(*) n FROM alert_incidents').first('n'), 0);
});

await test('invitation retries preserve bytes and key, resend rotates both, revocation stops sends', async (t) => {
  const { env, id, payload } = await seedInvitation(t);
  const { DB } = env;
  const calls: unknown[] = [];
  const send = () =>
    handleEmail(env, { type: 'email', event: 'invitation', invitationId: id }, async (_, init) => {
      calls.push([new Headers(init?.headers).get('idempotency-key'), init?.body]);
      return Response.json({}, { status: 503 });
    });
  await send();
  await DB.prepare('UPDATE invitation_emails SET next_attempt_at=0').run();
  await send();
  await DB.prepare(
    'UPDATE invitation_emails SET next_attempt_at=0,resend_count=1,encrypted_payload=?',
  )
    .bind(await payload('rotated'))
    .run();
  await send();
  await DB.prepare('UPDATE admin_invitations SET revoked_at=1').run();
  await DB.prepare('UPDATE invitation_emails SET next_attempt_at=0').run();
  await send();
  assert.deepEqual(calls, [
    [`invitation/${id}/0`, 'original'],
    [`invitation/${id}/0`, 'original'],
    [`invitation/${id}/1`, 'rotated'],
  ]);
});

await test('chat rechecks app and grants, retries transient failures and preserves rotated tokens', async (t) => {
  const env = await fixture(t);
  const { DB } = env;
  const admin = crypto.randomUUID(),
    phone = crypto.randomUUID();
  await DB.batch([
    DB.prepare("INSERT INTO users(firebase_uid) VALUES ('admin'),('owner')"),
    DB.prepare("INSERT INTO user_permissions VALUES ('admin','chat:view_all')"),
    DB.prepare(`INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at,app) VALUES
      ('admin',?,'admin-token',1,'admin'),('owner',?,'phone-token',1,'mymada')`).bind(admin, phone),
    DB.prepare(
      "INSERT INTO chat_rooms(id,owner_uid,created_at,seen_by_admin) VALUES ('room','owner',1,0)",
    ),
    DB.prepare(`INSERT INTO chat_messages(id,room_id,text,sender_kind,sender_uid,sent_at) VALUES
      ('one','room','private','installation','owner',1),('two','room','private','installation','owner',2),
      ('three','room','private','installation','owner',3),('reply','room','private','admin','admin',4)`),
  ]);
  const sent: unknown[] = [];
  const send = (messageId: string, installationId: string) =>
    push(
      env,
      { type: 'fcm', event: 'chat_message', messageId, installationId },
      async (input, init) => {
        const url = input instanceof Request ? input.url : input.toString();
        if (url === 'https://oauth2.googleapis.com/token')
          return Response.json({ access_token: 'mock', expires_in: 3600 });
        sent.push(JSON.parse(init!.body as string).message);
        if (messageId !== 'reply') return Response.json({ name: 'ok' });
        if (sent.length === 2) return Response.json({}, { status: 503 });
        await DB.prepare("UPDATE user_devices SET fcm_token='rotated' WHERE installation_id=?")
          .bind(phone)
          .run();
        return Response.json(
          {
            error: {
              details: [
                {
                  '@type': 'type.googleapis.com/google.firebase.fcm.v1.FcmError',
                  errorCode: 'UNREGISTERED',
                },
              ],
            },
          },
          { status: 404 },
        );
      },
    );
  await send('one', admin);
  await DB.prepare("UPDATE user_devices SET app='mymada' WHERE installation_id=?")
    .bind(admin)
    .run();
  await send('two', admin);
  await DB.prepare("UPDATE user_devices SET app='admin' WHERE installation_id=?").bind(admin).run();
  await DB.prepare("DELETE FROM user_permissions WHERE permission='chat:view_all'").run();
  await send('three', admin);
  assert.deepEqual(sent, [
    {
      token: 'admin-token',
      data: { event: 'admin_chat' },
      android: { ttl: '3600s', collapse_key: 'admin_chat' },
    },
  ]);
  const retryAt = await send('reply', phone);
  assert.equal(
    retryAt,
    await DB.prepare(
      "SELECT next_attempt_at FROM chat_notifications WHERE message_id='reply'",
    ).first('next_attempt_at'),
  );
  assert.equal(
    await DB.prepare("SELECT completed_at FROM chat_notifications WHERE message_id='reply'").first(
      'completed_at',
    ),
    null,
  );
  await DB.prepare(
    "UPDATE chat_notifications SET next_attempt_at=0 WHERE message_id='reply'",
  ).run();
  await send('reply', phone);
  assert.equal(sent.length, 3);
  assert.equal(await DB.prepare('SELECT sum(stale_removed) n FROM alert_periods').first('n'), 0);
  assert.deepEqual(sent[1], {
    token: 'phone-token',
    data: {
      event: 'chat_message',
      message_id: 'reply',
      room_id: 'room',
      title: 'MyMada',
      msg: 'You have a new message.',
    },
    android: { ttl: '3600s', collapse_key: 'chat_message' },
  });
  assert.equal(
    await DB.prepare("SELECT outcome FROM chat_notifications WHERE message_id='reply'").first(
      'outcome',
    ),
    'unregistered_preserved',
  );
  assert.equal(
    await DB.prepare('SELECT fcm_token FROM user_devices WHERE installation_id=?')
      .bind(phone)
      .first('fcm_token'),
    'rotated',
  );
});

await test('activation delivery', async (t) => {
  const env = await fixture(t);
  const db = env.DB;
  const keys = await activationKeys(env.ACTIVATION_KEY);
  const deliverEmail = (requestId: string, request: typeof fetch) =>
    handleEmail(env, { type: 'email', event: 'activation', requestId }, request);
  const notifyActivation = (requestId: string, installationId: string, request: typeof fetch) =>
    push(env, { type: 'fcm', event: 'activation_approved', requestId, installationId }, request);
  const seed = async (age = 0) => {
    const id = crypto.randomUUID();
    const uid = `delivery-${id}`;
    const issued = Date.now() - age;
    const expires = issued + 259200000;

    const code = '0123',
      token = crypto.randomUUID();
    const message = emailMessage(
      env.ACTIVATION_LINK_URL,
      id,
      `${id}@example.test`,
      expires,
      code,
      token,
    );
    const payload = await encrypt(keys.aes, id, { code, token, message });
    await db.batch([
      db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').bind(uid),
      db
        .prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
        VALUES (?,?,'Test',?,'Volunteer','pending',?)`)
        .bind(id, uid, `${id}@example.test`, issued),
      db
        .prepare(`UPDATE access_requests SET status='approved',reviewed_by='admin',reviewed_at=?,
        issued_at=?,expires_at=? WHERE id=?`)
        .bind(issued, issued, expires, id),
      db
        .prepare(`INSERT INTO activation_emails(request_id,encrypted_payload,created_at,queued_at)
        VALUES (?,?,?,?)`)
        .bind(id, payload, issued, issued),
    ]);

    return { id, uid, code, token };
  };
  const email = (id: string) =>
    db.prepare('SELECT * FROM activation_emails WHERE request_id=?').bind(id).first();
  const active = (id: string) =>
    db
      .prepare('SELECT activated_at FROM access_requests WHERE id=?')
      .bind(id)
      .first('activated_at');
  const outcome = (id: string) =>
    db
      .prepare('SELECT outcome FROM activation_notifications WHERE request_id=?')
      .bind(id)
      .first('outcome');

  await t.test('activation claims stop at exactly 23 hours', async (t) => {
    const { id } = await seed();
    await checkRetryClaims(t, env, { type: 'email', event: 'activation', requestId: id });
  });

  await t.test('missing activation key cannot page for an expired job', async () => {
    const active = await seed();
    const expired = await seed(259200001);
    for (const { id } of [active, expired]) {
      await handleEmail(
        { ...env, ACTIVATION_KEY: undefined },
        { type: 'email', event: 'activation', requestId: id },
        async () => assert.fail('missing activation key'),
        { id: crypto.randomUUID(), attempts: 4 },
      );
    }
    assert.deepEqual(
      (
        await db
          .prepare(
            "SELECT job_id FROM alert_incidents WHERE event='activation' AND job_id IN (?,?)",
          )
          .bind(active.id, expired.id)
          .all()
      ).results,
      [{ job_id: active.id }],
    );
  });

  await t.test('expired requests cannot send', async () => {
    const row = await seed(259200001);
    let sent = false;
    await deliverEmail(row.id, async () => {
      sent = true;
      return Response.json({ id: 'unexpected' });
    });
    assert.equal(sent, false);
  });
  await t.test(
    'terminal failures roll back together and group explicit resend generations',
    async () => {
      const { id } = await seed();
      const reject = async () => new Response(null, { status: 422 });
      await db
        .prepare(`CREATE TRIGGER fail_capture BEFORE INSERT ON alert_occurrences
      BEGIN SELECT RAISE(ABORT,'storage unavailable'); END`)
        .run();
      await assert.rejects(deliverEmail(id, reject), /storage unavailable/);
      assert.equal((await email(id))!.last_error, null);
      assert.equal(
        await db.prepare('SELECT id FROM alert_incidents WHERE job_id=?').bind(id).first(),
        null,
      );
      await db.prepare('DROP TRIGGER fail_capture').run();
      for (const generation of [0, 0, 1]) {
        await db
          .prepare(
            'UPDATE activation_emails SET lease_until=0,next_attempt_at=0,resend_count=? WHERE request_id=?',
          )
          .bind(generation, id)
          .run();
        await deliverEmail(id, reject);
      }
      assert.deepEqual(
        await db
          .prepare(`SELECT occurrences,count(*) n FROM alert_incidents
      JOIN alert_occurrences ON incident_id=id WHERE job_id=? GROUP BY id`)
          .bind(id)
          .first(),
        { occurrences: 2, n: 2 },
      );
    },
  );
  await t.test(
    'ambiguous delivery retries identical bytes/key; leases prevent parallel sends and acceptance queues push',
    async () => {
      const row = await seed();
      const installation = crypto.randomUUID();
      await db
        .prepare(
          'INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES (?,?,?,?)',
        )
        .bind(row.uid, installation, `token-${row.id}`, Date.now())
        .run();
      await db
        .prepare(
          "INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at,app) VALUES (?,?,?,?,'admin')",
        )
        .bind(row.uid, crypto.randomUUID(), `admin-${row.id}`, Date.now())
        .run();
      const calls: { key: string | null; body: string }[] = [];
      const send: typeof fetch = async (url, options) => {
        assert.equal(url, 'https://api.resend.com/emails');
        assert.equal(options?.redirect, 'manual');
        assert.equal(new Headers(options?.headers).get('authorization'), 'Bearer test-resend');
        assert.equal(typeof options?.body, 'string');
        calls.push({
          key: new Headers(options?.headers).get('idempotency-key'),
          body: options?.body as string,
        });
        if (calls.length === 1) throw new Error('Provider accepted but response was lost');
        return Response.json({ id: 'email-accepted' });
      };
      await Promise.all([deliverEmail(row.id, send), deliverEmail(row.id, send)]);
      assert.equal(calls.length, 1);
      assert.equal((await email(row.id))!.sent_at, null);
      assert.equal(
        await db
          .prepare('SELECT count(*) n FROM activation_notifications WHERE request_id=?')
          .bind(row.id)
          .first('n'),
        0,
      );
      await db
        .prepare('UPDATE activation_emails SET next_attempt_at=0 WHERE request_id=?')
        .bind(row.id)
        .run();
      await deliverEmail(row.id, send);
      assert.deepEqual(calls[0], calls[1]);
      assert.ok((await email(row.id))!.sent_at);
      const message = JSON.parse(calls[0]!.body);
      assert.equal(message.from, 'MyMada <noreply@mymada.atlow.dev>');
      assert.ok(message.text.includes(row.code));
      assert.ok(message.text.includes(`#id=${row.id}&token=${row.token}`));
      assert.equal(message.html, undefined);
      assert.equal(
        await db
          .prepare('SELECT count(*) n FROM activation_notifications WHERE request_id=?')
          .bind(row.id)
          .first('n'),
        1,
      );
      await deliverEmail(row.id, send);
      assert.equal(calls.length, 2);
      for (let count = 1; count <= 3; count++) {
        await db
          .prepare('UPDATE activation_emails SET sent_at=NULL,resend_count=? WHERE request_id=?')
          .bind(count, row.id)
          .run();
        await deliverEmail(row.id, send);
        assert.equal(calls.at(-1)?.key, `activation/${row.id}/${count}`);
      }
    },
  );

  await t.test(
    'stale leases recover, provider limits back off, and retries stop before the idempotency window expires',
    async () => {
      const row = await seed();

      await db
        .prepare(
          'UPDATE activation_emails SET lease_id=?,lease_until=?,first_attempt_at=? WHERE request_id=?',
        )
        .bind('crashed-worker', Date.now() - 1, Date.now() - 100_000, row.id)
        .run();
      await deliverEmail(
        row.id,
        async () => new Response(null, { status: 429, headers: { 'retry-after': '600' } }),
      );
      assert.ok(Number((await email(row.id))!.next_attempt_at) >= Date.now() + 590_000);
      assert.equal((await email(row.id))!.last_error, 'resend_http_429');
      await db
        .prepare(
          'UPDATE activation_emails SET next_attempt_at=0,first_attempt_at=? WHERE request_id=?',
        )
        .bind(Date.now() - 24 * 60 * 60_000, row.id)
        .run();
      await deliverEmail(row.id, async () => {
        assert.fail('Unsafe retry outside provider window');
      });
      assert.equal((await email(row.id))!.sent_at, null);
    },
  );

  await t.test(
    'previous-version encrypted intents acquire a frozen message and corrupted ciphertext never sends',
    async () => {
      const row = await seed();
      await db
        .prepare('UPDATE activation_emails SET encrypted_payload=? WHERE request_id=?')
        .bind(await encrypt(keys.aes, row.id, { code: row.code, token: row.token }), row.id)
        .run();
      await deliverEmail(row.id, async (_url, options) => {
        assert.equal(typeof options?.body, 'string');
        const body = options?.body as string;
        assert.ok(body.includes(row.code));
        return Response.json({ id: 'old-intent' });
      });
      assert.ok(
        (await decrypt(keys.aes, row.id, String((await email(row.id))!.encrypted_payload))).message,
      );
      const corrupt = await seed();
      await db
        .prepare('UPDATE activation_emails SET encrypted_payload=? WHERE request_id=?')
        .bind('{}', corrupt.id)
        .run();
      await deliverEmail(corrupt.id, async () => {
        assert.fail('Corrupt credentials sent');
      });
      assert.equal((await email(corrupt.id))!.sent_at, null);
      assert.equal((await email(corrupt.id))!.last_error, 'delivery_failed');
    },
  );

  await t.test(
    'FCM follows provider acceptance, contains no credentials, and invalid-token cleanup preserves rotations',
    async () => {
      const row = await seed();
      const installation = crypto.randomUUID();
      const oldToken = `old-${row.id}`;
      await db
        .prepare(
          'INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES (?,?,?,?)',
        )
        .bind(row.uid, installation, oldToken, Date.now())
        .run();
      await notifyActivation(row.id, installation, async () => {
        assert.fail('Push before email');
      });
      await deliverEmail(row.id, async () => Response.json({ id: 'push-email' }));
      let sends = 0;
      const fcm: typeof fetch = async (url, options) => {
        const address = url instanceof Request ? url.url : url.toString();
        if (address === 'https://oauth2.googleapis.com/token') {
          return Response.json({
            access_token: 'push-access',
            expires_in: 3600,
            token_type: 'Bearer',
          });
        }
        assert.equal(address, 'https://fcm.googleapis.com/v1/projects/test-project/messages:send');
        assert.equal(typeof options?.body, 'string');
        const body = options?.body as string;
        const { message } = JSON.parse(body);
        assert.equal(message.token, oldToken);
        assert.equal(message.data.code, '');
        assert.equal(message.data.token, undefined);
        assert.equal(message.data.request_id, row.id);
        assert.ok(!body.includes(row.token));
        sends++;
        await db
          .prepare('UPDATE user_devices SET fcm_token=? WHERE installation_id=?')
          .bind(`new-${row.id}`, installation)
          .run();
        return Response.json(
          {
            error: {
              details: [
                {
                  '@type': 'type.googleapis.com/google.firebase.fcm.v1.FcmError',
                  errorCode: 'UNREGISTERED',
                },
              ],
            },
          },
          { status: 404 },
        );
      };
      await notifyActivation(row.id, installation, fcm);
      assert.equal(sends, 1);
      assert.equal(await outcome(row.id), 'unregistered_preserved');
      assert.equal(
        await db
          .prepare('SELECT fcm_token FROM user_devices WHERE installation_id=?')
          .bind(installation)
          .first('fcm_token'),
        `new-${row.id}`,
      );
      await notifyActivation(row.id, installation, fcm);
      assert.equal(sends, 1);
      assert.equal(await active(row.id), null);
    },
  );
  await t.test(
    'FCM failures retry without affecting email, stop at the cap, and delete only explicitly unregistered tokens',
    async () => {
      const row = await seed();
      const installation = crypto.randomUUID();
      await db
        .prepare(
          'INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES (?,?,?,?)',
        )
        .bind(row.uid, installation, `dead-${row.id}`, Date.now())
        .run();
      await deliverEmail(row.id, async () => Response.json({ id: 'fcm-retry-email' }));
      let status = 503;
      let sends = 0;
      const fcm: typeof fetch = async (url) => {
        const address = url instanceof Request ? url.url : url.toString();
        if (address === 'https://oauth2.googleapis.com/token')
          return Response.json({
            access_token: 'push-access',
            expires_in: 3600,
            token_type: 'Bearer',
          });
        sends++;
        return Response.json(
          {
            error: {
              details: [
                {
                  '@type': 'type.googleapis.com/google.firebase.fcm.v1.FcmError',
                  errorCode: status === 404 ? 'UNREGISTERED' : 'UNAVAILABLE',
                },
              ],
            },
          },
          { status },
        );
      };
      await notifyActivation(row.id, installation, fcm);
      assert.equal(sends, 1);
      await notifyActivation(row.id, installation, fcm);
      assert.equal(sends, 1);
      assert.equal(await outcome(row.id), 'retryable_failure');
      assert.ok((await email(row.id))!.sent_at);
      await db
        .prepare(
          'UPDATE activation_notifications SET attempts=10,next_attempt_at=0 WHERE request_id=?',
        )
        .bind(row.id)
        .run();
      await notifyActivation(row.id, installation, fcm);
      assert.equal(sends, 1);
      await db
        .prepare('UPDATE activation_notifications SET attempts=1 WHERE request_id=?')
        .bind(row.id)
        .run();
      status = 404;
      await notifyActivation(row.id, installation, fcm);
      assert.equal(sends, 2);
      assert.equal(await outcome(row.id), 'unregistered_removed');
      assert.equal(
        await db.prepare('SELECT sum(stale_removed) n FROM alert_periods').first('n'),
        1,
      );
      assert.equal(
        await db
          .prepare('SELECT count(*) n FROM user_devices WHERE installation_id=?')
          .bind(installation)
          .first('n'),
        0,
      );
    },
  );
  await t.test('activation expiry stops retries before the tenth attempt', async () => {
    const row = await seed(259200000 - 60_000);
    const installation = crypto.randomUUID();
    await db
      .prepare(
        'INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES (?,?,?,?)',
      )
      .bind(row.uid, installation, `expiring-${row.id}`, Date.now())
      .run();
    await deliverEmail(row.id, async () => Response.json({ id: 'accepted' }));
    assert.equal(
      await notifyActivation(row.id, installation, async () => {
        throw new Error('timeout');
      }),
      undefined,
    );
    assert.deepEqual(
      await db
        .prepare(`SELECT attempts,reason FROM alert_incidents
      JOIN alert_occurrences ON incident_id=id WHERE job_id=?`)
        .bind(row.id)
        .first(),
      { attempts: 1, reason: 'exhausted' },
    );
  });
  await t.test('missing device is terminal but is not reported as FCM acceptance', async () => {
    const row = await seed();
    const installation = crypto.randomUUID();
    await db
      .prepare(
        'INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES (?,?,?,?)',
      )
      .bind(row.uid, installation, `missing-${row.id}`, Date.now())
      .run();
    await deliverEmail(row.id, async () => Response.json({ id: 'missing-device-email' }));
    await db.prepare('DELETE FROM user_devices WHERE installation_id=?').bind(installation).run();
    await notifyActivation(row.id, installation, async () => {
      assert.fail('No FCM request should be made without a device');
    });
    assert.equal(await outcome(row.id), 'device_missing');
    assert.ok(
      await db
        .prepare('SELECT completed_at FROM activation_notifications WHERE request_id=?')
        .bind(row.id)
        .first('completed_at'),
    );
  });
});
