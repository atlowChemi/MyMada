import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';

export async function testAccessApi(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
) {
  const db = await mf.getD1Database('DB');
  for (const file of (await readdir('migrations')).filter((name) => name.endsWith('.sql')).sort()) {
    const sql = await readFile(`migrations/${file}`, 'utf8');
    for (const statement of sql
      .replace(/^--.*$/gm, '')
      .trim()
      .split(/\n\s*\n/)) {
      await db.prepare(statement).run();
    }
  }
  const all = [
    'codes:view',
    'codes:approve',
    'admin_permissions:view',
    'admin_permissions:add',
    'admin_permissions:delete',
  ];
  const seed = (uid: string, grants: string[]) =>
    db
      .prepare('INSERT INTO admin_permissions(firebase_uid,grants) VALUES (?,?)')
      .bind(uid, JSON.stringify(grants))
      .run();
  const call = async (uid: string | null, path: string, method = 'GET', body?: unknown) =>
    mf.dispatchFetch(`https://backend/api/access${path}`, {
      method,
      headers: {
        ...(uid ? { authorization: `Bearer ${await token(uid)}` } : {}),
        'content-type': 'application/json',
      },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    });
  const request = () => ({
    id: crypto.randomUUID(),
    name: 'Example',
    email: 'test@example.test',
    reason: 'Volunteer',
  });
  const cases: Promise<void>[] = [];

  cases[cases.length] = t.test(
    'request API validates payloads, isolates ownership and handles concurrent retries',
    async () => {
      assert.equal((await call(null, '/requests')).status, 401);
      const data = request();
      assert.equal(
        (await call('request-owner', '/requests', 'POST', { ...data, status: 'approved' })).status,
        400,
      );
      assert.equal(
        (await call('request-owner', '/requests', 'POST', { ...data, email: 'invalid' })).status,
        400,
      );
      assert.equal(
        (await call('request-owner', '/requests', 'POST', { ...data, id: 'invalid' })).status,
        400,
      );
      assert.equal(
        (await call('request-owner', '/requests', 'POST', { ...data, reason: 'x'.repeat(9000) }))
          .status,
        413,
      );
      const submitted = await Promise.all([
        call('request-owner', '/requests', 'POST', data),
        call('request-owner', '/requests', 'POST', data),
      ]);
      assert.deepEqual(
        submitted.map((r) => r.status).sort((a, b) => a - b),
        [200, 201],
      );
      assert.equal(
        (await call('request-owner', '/requests', 'POST', { ...data, reason: 'different' })).status,
        409,
      );
      assert.equal((await call('request-attacker', '/requests', 'POST', data)).status, 409);
      assert.equal((await call('request-attacker', `/requests/${data.id}`)).status, 404);
      assert.deepEqual(await (await call('request-attacker', '/requests')).json(), {
        requests: [],
        next: null,
      });
      assert.equal((await call('request-owner', '/requests', 'POST', request())).status, 409);
      const own = (await (await call('request-owner', `/requests/${data.id}`)).json()) as Record<
        string,
        unknown
      >;
      assert.equal(own.state, 'pending');
      assert.equal(own.legacy_record, undefined);
      assert.equal(
        (
          await call('request-owner', `/admin/requests/${data.id}/review`, 'POST', {
            decision: 'approved',
          })
        ).status,
        403,
      );
      const concurrent = await Promise.all([
        call('race-owner', '/requests', 'POST', request()),
        call('race-owner', '/requests', 'POST', request()),
      ]);
      assert.deepEqual(
        concurrent.map((r) => r.status).sort((a, b) => a - b),
        [201, 409],
      );
    },
  );

  cases[cases.length] = t.test(
    'review checks live grants, fixes the decision and atomically queues encrypted credentials',
    async () => {
      await seed('review-admin', all);
      await seed('review-other', all);
      const data = request();
      assert.equal((await call('review-owner', '/requests', 'POST', data)).status, 201);
      const decision = { decision: 'approved' };
      const response = await call(
        'review-admin',
        `/admin/requests/${data.id}/review`,
        'POST',
        decision,
      );
      assert.equal(response.status, 200, await response.clone().text());
      const row = (await response.json()) as Record<string, unknown>;
      assert.equal(row.state, 'approved');
      assert.equal(row.code, undefined);
      assert.equal(row.link_verifier, undefined);
      const privateRow = await db
        .prepare('SELECT * FROM access_requests WHERE id=?')
        .bind(data.id)
        .first();
      assert.equal(
        Number(privateRow!.expires_at) - Number(privateRow!.issued_at),
        72 * 60 * 60 * 1000,
      );
      assert.equal(
        (await call('review-admin', `/admin/requests/${data.id}/review`, 'POST', decision)).status,
        200,
      );
      assert.equal(
        (
          await call('review-other', `/admin/requests/${data.id}/review`, 'POST', {
            decision: 'rejected',
          })
        ).status,
        409,
      );
      const secrets = await db
        .prepare('SELECT * FROM activation_credentials WHERE request_id=?')
        .bind(data.id)
        .first();
      assert.match(String(secrets?.code_verifier), /^[a-f0-9]{64}$/);
      const job = await db
        .prepare('SELECT encrypted_payload FROM activation_emails WHERE request_id=?')
        .bind(data.id)
        .first<{ encrypted_payload: string }>();
      const payload = JSON.parse(job!.encrypted_payload);
      assert.equal(payload.version, 1);
      assert.equal(payload.code, undefined);
      assert.equal(payload.token, undefined);
      const key = await crypto.subtle.importKey('raw', new Uint8Array(32).fill(7), 'HKDF', false, [
        'deriveKey',
      ]);
      const aes = await crypto.subtle.deriveKey(
        {
          name: 'HKDF',
          hash: 'SHA-256',
          salt: new Uint8Array(32),
          info: new TextEncoder().encode('activation-email-v1'),
        },
        key,
        { name: 'AES-GCM', length: 256 },
        false,
        ['decrypt'],
      );
      const bytes = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));
      const clear = JSON.parse(
        new TextDecoder().decode(
          await crypto.subtle.decrypt(
            {
              name: 'AES-GCM',
              iv: bytes(payload.iv),
              additionalData: new TextEncoder().encode(data.id),
            },
            aes,
            bytes(payload.ciphertext),
          ),
        ),
      );
      assert.match(clear.code, /^\d{4}$/);
      assert.match(clear.token, /^[A-Za-z0-9_-]{43}$/);
      await db
        .prepare('DELETE FROM admin_permissions WHERE firebase_uid=?')
        .bind('review-admin')
        .run();
      assert.equal((await call('review-admin', '/admin/requests')).status, 403);
      assert.equal(
        (await call('review-admin', `/admin/requests/${data.id}/review`, 'POST', decision)).status,
        403,
      );
    },
  );

  cases[cases.length] = t.test(
    'competing reviews have one winner and rejected requests allow new history',
    async () => {
      await seed('decision-admin', ['codes:view', 'codes:approve']);
      await seed('decision-other', ['codes:view', 'codes:approve']);
      const data = request();
      await call('decision-owner', '/requests', 'POST', data);
      const results = await Promise.all([
        call('decision-admin', `/admin/requests/${data.id}/review`, 'POST', {
          decision: 'rejected',
          reason: 'Not eligible',
        }),
        call('decision-other', `/admin/requests/${data.id}/review`, 'POST', {
          decision: 'rejected',
          reason: 'Different',
        }),
      ]);
      assert.deepEqual(
        results.map((r) => r.status).sort((a, b) => a - b),
        [200, 409],
      );
      assert.equal((await call('decision-owner', '/requests', 'POST', request())).status, 201);
      const history = (await (await call('decision-owner', '/requests')).json()) as {
        requests: unknown[];
      };
      assert.equal(history.requests.length, 2);
      assert.equal(
        await db
          .prepare('SELECT count(*) AS n FROM activation_emails WHERE request_id=?')
          .bind(data.id)
          .first('n'),
        0,
      );
    },
  );

  cases[cases.length] = t.test(
    'permission management rejects self edits, missing prerequisites and escalation',
    async () => {
      await seed('permission-admin', all);
      await seed('permission-limited', ['admin_permissions:view', 'admin_permissions:add']);
      const put = (actor: string, grants: string[], target = 'permission-target') =>
        call(actor, `/admin/permissions/${target}`, 'PUT', { permissions: grants });
      assert.equal((await put('permission-admin', [], 'permission-admin')).status, 403);
      assert.equal((await put('permission-admin', ['codes:approve'])).status, 400);
      assert.equal((await put('permission-admin', ['admin_permissions:add'])).status, 400);
      assert.equal((await put('permission-admin', ['unknown'])).status, 400);
      assert.equal((await put('permission-admin', ['codes:view', 'codes:view'])).status, 400);
      assert.equal((await put('permission-limited', ['codes:view'])).status, 403);
      assert.equal((await put('permission-admin', ['codes:view', 'codes:approve'])).status, 200);
      assert.equal((await put('permission-admin', ['codes:approve'])).status, 400);
      assert.equal((await put('permission-limited', [])).status, 403);
      assert.equal((await call('permission-target', '/admin/requests')).status, 200);
      assert.equal((await put('permission-admin', [])).status, 200);
      assert.equal((await call('permission-target', '/admin/requests')).status, 403);
      assert.deepEqual(
        await (await call('permission-admin', '/admin/permissions/permission-target')).json(),
        { uid: 'permission-target', permissions: [] },
      );
      await assert.rejects(
        seed('invalid-direct', ['codes:approve']),
        /missing_permission_prerequisite/,
      );
    },
  );
  cases[cases.length] = t.test(
    'concurrent approval retries issue once and delivery-intent failure rolls back approval',
    async () => {
      await seed('atomic-admin', ['codes:view', 'codes:approve']);
      const data = request();
      await call('atomic-owner', '/requests', 'POST', data);
      const reviews = await Promise.all([
        call('atomic-admin', `/admin/requests/${data.id}/review`, 'POST', { decision: 'approved' }),
        call('atomic-admin', `/admin/requests/${data.id}/review`, 'POST', { decision: 'approved' }),
      ]);
      assert.deepEqual(
        reviews.map((r) => r.status),
        [200, 200],
      );
      assert.equal(
        await db
          .prepare('SELECT count(*) AS n FROM activation_emails WHERE request_id=?')
          .bind(data.id)
          .first('n'),
        1,
      );
      const failed = request();
      await call('failed-owner', '/requests', 'POST', failed);
      // This UUID is generated locally, never supplied by the API caller.
      await db
        .prepare(`CREATE TRIGGER fail_email BEFORE INSERT ON activation_emails
      WHEN NEW.request_id='${failed.id}' BEGIN SELECT RAISE(ABORT, 'injected_failure'); END`)
        .run();
      try {
        assert.equal(
          (
            await call('atomic-admin', `/admin/requests/${failed.id}/review`, 'POST', {
              decision: 'approved',
            })
          ).status,
          500,
        );
        assert.equal(
          await db
            .prepare('SELECT status FROM access_requests WHERE id=?')
            .bind(failed.id)
            .first('status'),
          'pending',
        );
        assert.equal(
          await db
            .prepare('SELECT count(*) AS n FROM activation_credentials WHERE request_id=?')
            .bind(failed.id)
            .first('n'),
          0,
        );
      } finally {
        await db.prepare('DROP TRIGGER fail_email').run();
      }
    },
  );
  await Promise.all(cases);
}
