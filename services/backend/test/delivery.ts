import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { activationKeys, credentials, decrypt, encrypt } from '../src/activation.ts';
import { deliverEmail, deliverReviewNotifications, notifyActivation } from '../src/delivery.ts';
import type { ApiBindings } from '../src/http.ts';

export async function testDelivery(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
  serviceAccount: string,
) {
  const db = await mf.getD1Database('DB');
  const env: ApiBindings = {
    DB: db,
    FIREBASE_PROJECT_ID: 'test-project',
    FIREBASE_SERVICE_ACCOUNT: serviceAccount,
    ACTIVATION_KEY: btoa(String.fromCharCode(...new Uint8Array(32).fill(7))),
    RESEND_API_KEY: 'test-resend',
    ACTIVATION_LINK_URL: 'https://activation.invalid/activate',
  };
  const keys = await activationKeys(env.ACTIVATION_KEY);
  const call = async (
    uid: string | null,
    id: string,
    action: string,
    body?: unknown,
    method = 'POST',
  ) =>
    mf.dispatchFetch(`https://backend/api/requests/${id}/${action}`, {
      method,
      headers: {
        ...(uid ? { authorization: `Bearer ${await token(uid)}` } : {}),
        'content-type': 'application/json',
      },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    });
  const seed = async (age = 0) => {
    const id = crypto.randomUUID();
    const uid = `delivery-${id}`;
    const issued = Date.now() - age;
    const expires = issued + 259200000;
    const secret = await credentials(env, id, `${id}@example.test`, expires);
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
        .prepare(`INSERT INTO activation_credentials(request_id,code_verifier,link_verifier)
        VALUES (?,?,?)`)
        .bind(id, secret.codeVerifier, secret.linkVerifier),
      db
        .prepare(`INSERT INTO activation_emails(request_id,encrypted_payload,created_at,queued_at)
        VALUES (?,?,?,?)`)
        .bind(id, secret.payload, issued, issued),
    ]);
    return { id, uid, expires, ...(await decrypt(keys.aes, id, secret.payload)) };
  };
  const email = (id: string) =>
    db.prepare('SELECT * FROM activation_emails WHERE request_id=?').bind(id).first();
  const active = (id: string) =>
    db
      .prepare('SELECT activated_at FROM access_requests WHERE id=?')
      .bind(id)
      .first('activated_at');
  const arr: Promise<void>[] = [];
  const outcome = (id: string) =>
    db
      .prepare('SELECT outcome FROM activation_notifications WHERE request_id=?')
      .bind(id)
      .first('outcome');
  let staleId = '';

  await t.test(
    'review alerts isolate apps and grants, retry and suppress resolved or revoked work',
    async () => {
      await db.batch([
        db.prepare(
          "INSERT INTO users(firebase_uid) VALUES ('review-codes'),('review-dict'),('review-author')",
        ),
        db.prepare(
          "INSERT INTO user_permissions VALUES ('review-codes','codes:view'),('review-dict','dictionary:view')",
        ),
        ...[
          ['review-codes', 'admin', 'codes-device'],
          ['review-dict', 'admin', 'dict-device'],
          ['review-codes', 'mymada', 'wrong-app'],
        ].map(([uid, app, token]) =>
          db
            .prepare(
              'INSERT INTO user_devices(user_uid,installation_id,app,fcm_token,updated_at) VALUES (?,?,?,?,1)',
            )
            .bind(uid, crypto.randomUUID(), app, token),
        ),
      ]);
      const request = (id: string) =>
        db
          .prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
      VALUES (?,?,'Private','private@example.test','Private','pending',1)`)
          .bind(id, id)
          .run();
      const suggest = (id: string) =>
        db
          .prepare(`INSERT INTO dictionary_suggestions(id,owner_id,name,definition,version,updated_at)
      VALUES (?,'review-author','Private','Private','v1',1)`)
          .bind(id)
          .run();
      await request('review-one');
      await suggest('suggest-one');
      const sent: unknown[] = [];
      const fcm: typeof fetch = async (url, options) => {
        if (
          (url instanceof Request ? url.url : url.toString()) ===
          'https://oauth2.googleapis.com/token'
        )
          return Response.json({ access_token: 'mock', expires_in: 3600 });
        const { token, data } = JSON.parse(options!.body as string).message;
        sent.push({ token, data });
        return sent.length === 1
          ? Response.json({}, { status: 503 })
          : Response.json({ name: 'ok' });
      };
      const codes = () => deliverReviewNotifications(env, 'admin_activation', fcm);
      const dictionary = () => deliverReviewNotifications(env, 'admin_dictionary', fcm);
      await Promise.all([codes(), codes()]);
      assert.equal(sent.length, 1);
      await db
        .prepare("UPDATE review_notifications SET next_attempt_at=0 WHERE source_id='review-one'")
        .run();
      await codes();
      await dictionary();
      const activation = { token: 'codes-device', data: { event: 'admin_activation' } };
      assert.deepEqual(sent, [
        activation,
        activation,
        { token: 'dict-device', data: { event: 'admin_dictionary' } },
      ]);
      await request('review-two');
      await suggest('suggest-two');
      await db.prepare("DELETE FROM user_permissions WHERE user_uid='review-dict'").run();
      await db
        .prepare(
          "UPDATE access_requests SET status='rejected',reviewed_by='review-codes',reviewed_at=2 WHERE id='review-two'",
        )
        .run();
      await codes();
      await dictionary();
      assert.equal(sent.length, 3);
      assert.equal(
        await db.prepare('SELECT count(*) AS n FROM review_notifications').first('n'),
        0,
      );
      await db
        .prepare("DELETE FROM user_devices WHERE user_uid IN ('review-codes','review-dict')")
        .run();
    },
  );

  arr[arr.length] = t.test(
    'redemption requires the owner and POST; concurrent code/link redemption consumes once',
    async () => {
      const row = await seed();
      assert.equal((await call(null, row.id, 'redeem', { code: row.code })).status, 401);
      assert.equal(
        (await call('delivery-attacker', row.id, 'redeem', { token: row.token })).status,
        404,
      );
      assert.equal((await call(row.uid, row.id, 'redeem', undefined, 'GET')).status, 404);
      const landing = await mf.dispatchFetch(
        `https://backend/activate#id=${row.id}&token=${row.token}`,
      );
      assert.equal(landing.status, 200);
      assert.equal(landing.headers.get('referrer-policy'), 'no-referrer');
      assert.equal(await active(row.id), null);
      assert.equal(
        (await call(row.uid, row.id, 'redeem', { code: row.code, token: row.token })).status,
        400,
      );
      assert.equal((await call(row.uid, row.id, 'redeem', { code: '1' })).status, 400);
      const responses = await Promise.all([
        call(row.uid, row.id, 'redeem', { code: row.code }),
        call(row.uid, row.id, 'redeem', { token: row.token }),
      ]);
      assert.deepEqual(
        responses.map((r) => r.status).sort((a, b) => a - b),
        [200, 409],
      );
      assert.ok(await active(row.id));
      assert.equal(
        await db
          .prepare('SELECT consumed_at FROM activation_credentials WHERE request_id=?')
          .bind(row.id)
          .first('consumed_at'),
        await active(row.id),
      );
      assert.equal((await call(row.uid, row.id, 'redeem', { token: row.token })).status, 409);
    },
  );

  arr[arr.length] = t.test(
    'five failed attempts persist across concurrent calls; a valid link survives manual-code lockout',
    async () => {
      const row = await seed();
      const wrong = row.code === '0000' ? '0001' : '0000';
      await Promise.all(
        Array.from({ length: 8 }, () => call(row.uid, row.id, 'redeem', { code: wrong })),
      );
      assert.equal(
        await db
          .prepare('SELECT failed_attempts FROM activation_credentials WHERE request_id=?')
          .bind(row.id)
          .first('failed_attempts'),
        5,
      );
      assert.equal((await call(row.uid, row.id, 'redeem', { code: row.code })).status, 409);
      assert.equal((await call(row.uid, row.id, 'redeem', { token: row.token })).status, 200);
    },
  );

  arr[arr.length] = t.test(
    'expired requests cannot deliver, resend or redeem and do not activate',
    async () => {
      const row = await seed(259200001);
      assert.equal((await call(row.uid, row.id, 'redeem', { token: row.token })).status, 409);
      assert.equal(
        (await call(row.uid, row.id, 'resend', { id: crypto.randomUUID() })).status,
        409,
      );
      await deliverEmail(env, row.id, async () => {
        assert.fail('Expired email sent');
      });
      assert.equal(await active(row.id), null);
    },
  );

  arr[arr.length] = t.test(
    'activation and consumption roll back together on a database error',
    async () => {
      const row = await seed();
      const trigger = `fail_${row.id.replaceAll('-', '')}`;
      await db
        .prepare(`CREATE TRIGGER ${trigger} BEFORE UPDATE ON activation_credentials
      WHEN NEW.request_id='${row.id}' AND NEW.consumed_at IS NOT NULL
      BEGIN SELECT RAISE(ABORT,'injected_failure'); END`)
        .run();
      try {
        assert.equal((await call(row.uid, row.id, 'redeem', { code: row.code })).status, 500);
        assert.equal(await active(row.id), null);
      } finally {
        await db.prepare(`DROP TRIGGER ${trigger}`).run();
      }
      assert.equal((await call(row.uid, row.id, 'redeem', { code: row.code })).status, 200);
    },
  );

  arr[arr.length] = t.test(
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
      await Promise.all([deliverEmail(env, row.id, send), deliverEmail(env, row.id, send)]);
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
      await deliverEmail(env, row.id, send);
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
      await deliverEmail(env, row.id, send);
      assert.equal(calls.length, 2);
    },
  );

  arr[arr.length] = t.test(
    'resends are owner-only, idempotent, capped, preserve expiry and never reset code attempts',
    async () => {
      const row = await seed(120_000);
      await db
        .prepare('UPDATE activation_credentials SET failed_attempts=4 WHERE request_id=?')
        .bind(row.id)
        .run();
      const sends: string[] = [];
      const send: typeof fetch = async (_url, options) => {
        sends.push(new Headers(options?.headers).get('idempotency-key')!);
        return Response.json({ id: `accepted-${sends.length}` });
      };
      await deliverEmail(env, row.id, send);
      const retry = { id: crypto.randomUUID() };
      assert.equal((await call('resend-attacker', row.id, 'resend', retry)).status, 404);
      const responses = await Promise.all([
        call(row.uid, row.id, 'resend', retry),
        call(row.uid, row.id, 'resend', retry),
      ]);
      assert.deepEqual(
        responses.map((r) => r.status),
        [202, 202],
      );
      assert.equal((await email(row.id))!.resend_count, 1);
      assert.equal(
        (await call(row.uid, row.id, 'resend', { id: crypto.randomUUID() })).status,
        409,
      );
      for (let count = 1; count <= 3; count++) {
        await deliverEmail(env, row.id, send);
        await db
          .prepare('UPDATE activation_emails SET queued_at=0 WHERE request_id=?')
          .bind(row.id)
          .run();
        assert.equal(
          (await call(row.uid, row.id, 'resend', { id: crypto.randomUUID() })).status,
          count < 3 ? 202 : 409,
        );
      }
      assert.equal(new Set(sends).size, 4);
      assert.equal((await call(row.uid, row.id, 'resend', retry)).status, 202);
      assert.equal(
        await db
          .prepare('SELECT expires_at FROM access_requests WHERE id=?')
          .bind(row.id)
          .first('expires_at'),
        row.expires,
      );
      assert.equal(
        await db
          .prepare('SELECT failed_attempts FROM activation_credentials WHERE request_id=?')
          .bind(row.id)
          .first('failed_attempts'),
        4,
      );
    },
  );

  arr[arr.length] = t.test(
    'stale leases recover, provider limits back off, and retries stop before the idempotency window expires',
    async () => {
      const row = await seed();
      staleId = row.id;
      await db
        .prepare(
          'UPDATE activation_emails SET lease_id=?,lease_until=?,first_attempt_at=? WHERE request_id=?',
        )
        .bind('crashed-worker', Date.now() - 1, Date.now() - 100_000, row.id)
        .run();
      await deliverEmail(
        env,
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
      await deliverEmail(env, row.id, async () => {
        assert.fail('Unsafe retry outside provider window');
      });
      assert.equal((await email(row.id))!.sent_at, null);
    },
  );

  arr[arr.length] = t.test(
    'previous-version encrypted intents acquire a frozen message and corrupted ciphertext never sends',
    async () => {
      const row = await seed();
      await db
        .prepare('UPDATE activation_emails SET encrypted_payload=? WHERE request_id=?')
        .bind(await encrypt(keys.aes, row.id, { code: row.code, token: row.token }), row.id)
        .run();
      await deliverEmail(env, row.id, async (_url, options) => {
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
      await deliverEmail(env, corrupt.id, async () => {
        assert.fail('Corrupt credentials sent');
      });
      assert.equal((await email(corrupt.id))!.sent_at, null);
      assert.equal((await email(corrupt.id))!.last_error, 'delivery_failed');
    },
  );

  arr[arr.length] = t.test(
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
      await notifyActivation(env, row.id, installation, async () => {
        assert.fail('Push before email');
      });
      await deliverEmail(env, row.id, async () => Response.json({ id: 'push-email' }));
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
      await notifyActivation(env, row.id, installation, fcm);
      assert.equal(sends, 1);
      assert.equal(await outcome(row.id), 'unregistered_preserved');
      assert.equal(
        await db
          .prepare('SELECT fcm_token FROM user_devices WHERE installation_id=?')
          .bind(installation)
          .first('fcm_token'),
        `new-${row.id}`,
      );
      await notifyActivation(env, row.id, installation, fcm);
      assert.equal(sends, 1);
      assert.equal(await active(row.id), null);
    },
  );
  arr[arr.length] = t.test(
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
      await deliverEmail(env, row.id, async () => Response.json({ id: 'fcm-retry-email' }));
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
      await notifyActivation(env, row.id, installation, fcm);
      assert.equal(sends, 1);
      await notifyActivation(env, row.id, installation, fcm);
      assert.equal(sends, 1);
      assert.equal(await outcome(row.id), 'retryable_failure');
      assert.ok((await email(row.id))!.sent_at);
      await db
        .prepare(
          'UPDATE activation_notifications SET attempts=10,next_attempt_at=0 WHERE request_id=?',
        )
        .bind(row.id)
        .run();
      await notifyActivation(env, row.id, installation, fcm);
      assert.equal(sends, 1);
      await db
        .prepare('UPDATE activation_notifications SET attempts=1 WHERE request_id=?')
        .bind(row.id)
        .run();
      status = 404;
      await notifyActivation(env, row.id, installation, fcm);
      assert.equal(sends, 2);
      assert.equal(await outcome(row.id), 'unregistered_removed');
      assert.equal(
        await db
          .prepare('SELECT count(*) n FROM user_devices WHERE installation_id=?')
          .bind(installation)
          .first('n'),
        0,
      );
    },
  );
  arr[arr.length] = t.test(
    'missing device is terminal but is not reported as FCM acceptance',
    async () => {
      const row = await seed();
      const installation = crypto.randomUUID();
      await db
        .prepare(
          'INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES (?,?,?,?)',
        )
        .bind(row.uid, installation, `missing-${row.id}`, Date.now())
        .run();
      await deliverEmail(env, row.id, async () => Response.json({ id: 'missing-device-email' }));
      await db.prepare('DELETE FROM user_devices WHERE installation_id=?').bind(installation).run();
      await notifyActivation(env, row.id, installation, async () => {
        assert.fail('No FCM request should be made without a device');
      });
      assert.equal(await outcome(row.id), 'device_missing');
      assert.ok(
        await db
          .prepare('SELECT completed_at FROM activation_notifications WHERE request_id=?')
          .bind(row.id)
          .first('completed_at'),
      );
    },
  );
  arr[arr.length] = t.test('missing keys and unsafe link configuration fail closed', async () => {
    const id = crypto.randomUUID();
    for (const changes of [
      { ACTIVATION_KEY: '' },
      { ACTIVATION_KEY: 'invalid' },
      { RESEND_API_KEY: '' },
      { ACTIVATION_LINK_URL: 'http://unsafe.example/activate' },
    ]) {
      await assert.rejects(
        credentials({ ...env, ...changes }, id, 'test@example.test', Date.now() + 259200000),
        { status: 503 },
      );
    }
  });
  await Promise.all(arr);
  await t.test(
    'built Worker scheduled handler drains durable intents and stops aged retries',
    async () => {
      const row = await seed(120_000);
      const installation = crypto.randomUUID();
      await db
        .prepare(
          'INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES (?,?,?,?)',
        )
        .bind(row.uid, installation, `scheduled-${row.id}`, Date.now())
        .run();
      const result = await (await mf.getWorker()).scheduled();
      assert.equal(result.outcome, 'ok');
      assert.equal((await email(staleId))!.last_error, 'retry_window_elapsed');
      const delivered = await email(row.id);
      assert.equal(delivered!.last_error, null);
      assert.ok(
        delivered!.sent_at,
        'Worker must reach provider acceptance, not just finish the cron',
      );
      const notification = await db
        .prepare(
          'SELECT completed_at,last_error,outcome FROM activation_notifications WHERE request_id=? AND installation_id=?',
        )
        .bind(row.id, installation)
        .first();
      assert.equal(notification?.last_error, null);
      assert.ok(notification?.completed_at, 'Worker must complete the FCM notification');
      assert.equal(notification?.outcome, 'accepted');
    },
  );
}
