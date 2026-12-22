import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { credentials } from '../src/activation.ts';
import { activationKeys, decrypt } from '@mymada/common/activation';

export async function testDelivery(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
  waitForEmail: (id: string) => Promise<void>,
) {
  const db = await mf.getD1Database('DB');
  const env = {
    ACTIVATION_KEY: btoa(String.fromCharCode(...new Uint8Array(32).fill(7))),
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
    'expired requests cannot resend or redeem and do not activate',
    async () => {
      const row = await seed(259200001);
      assert.equal((await call(row.uid, row.id, 'redeem', { token: row.token })).status, 409);
      assert.equal(
        (await call(row.uid, row.id, 'resend', { id: crypto.randomUUID() })).status,
        409,
      );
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
    'resends are owner-only, idempotent, capped, preserve expiry and never reset code attempts',
    async () => {
      const row = await seed(120_000);
      await db
        .prepare('UPDATE activation_credentials SET failed_attempts=4 WHERE request_id=?')
        .bind(row.id)
        .run();

      await db
        .prepare('UPDATE activation_emails SET sent_at=1 WHERE request_id=?')
        .bind(row.id)
        .run();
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
      await waitForEmail(row.id);
      assert.equal(
        (await call(row.uid, row.id, 'resend', { id: crypto.randomUUID() })).status,
        409,
      );
      for (let count = 1; count <= 3; count++) {
        assert.equal((await email(row.id))!.resend_count, count);
        await db
          .prepare('UPDATE activation_emails SET queued_at=0,sent_at=1 WHERE request_id=?')
          .bind(row.id)
          .run();
        assert.equal(
          (await call(row.uid, row.id, 'resend', { id: crypto.randomUUID() })).status,
          count < 3 ? 202 : 409,
        );
      }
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

  arr[arr.length] = t.test('missing keys and unsafe link configuration fail closed', async () => {
    const id = crypto.randomUUID();
    for (const changes of [
      { ACTIVATION_KEY: '' },
      { ACTIVATION_KEY: 'invalid' },
      { ACTIVATION_LINK_URL: '' },
      { ACTIVATION_LINK_URL: 'http://unsafe.example/activate' },
    ]) {
      await assert.rejects(
        credentials({ ...env, ...changes }, id, 'test@example.test', Date.now() + 259200000),
        { status: 503 },
      );
    }
  });
  await Promise.all(arr);

  await t.test('expired retries allow an explicit resend before the hourly sweep', async () => {
    const row = await seed(86_400_000);
    await db
      .prepare('UPDATE activation_emails SET first_attempt_at=? WHERE request_id=?')
      .bind(Date.now() - 86_400_000, row.id)
      .run();
    assert.equal((await call(row.uid, row.id, 'resend', { id: crypto.randomUUID() })).status, 202);
    await waitForEmail(row.id);
  });

  await t.test(
    'only the hourly recovery publishes missed jobs and stops aged retries',
    async () => {
      const stale = await seed();
      await db
        .prepare('UPDATE activation_emails SET first_attempt_at=? WHERE request_id=?')
        .bind(Date.now() - 86400000, stale.id)
        .run();
      const row = await seed();
      const worker = await mf.getWorker();
      const hour = Math.floor(Date.now() / 3_600_000) * 3_600_000;
      await worker.scheduled({ scheduledTime: new Date(hour + 60_000) });
      assert.equal((await email(stale.id))!.last_error, null);
      const result = await worker.scheduled({ scheduledTime: new Date(hour) });
      assert.equal(result.outcome, 'ok');
      assert.equal((await email(stale.id))!.last_error, 'retry_window_elapsed');
      await waitForEmail(row.id);
      const queued = await email(row.id);
      assert.equal(queued!.sent_at, null);
      assert.equal(queued!.attempts, 0);
    },
  );
}
