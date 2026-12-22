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
      VALUES (?,'owner','Test','test@example.invalid','Test','pending',1),('pending','other','Test','a@example.invalid','Test','pending',1)`).bind(
      requestId,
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
  const activation = { ...push, event: 'activation_request', requestId: 'pending' } as const;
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
});
