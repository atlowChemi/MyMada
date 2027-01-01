import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { requireGrant } from '../src/access.ts';

export async function testAccessApi(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
) {
  const db = await mf.getD1Database('DB');
  const all = [
    'codes:view',
    'codes:approve',
    'admin_permissions:view',
    'admin_permissions:add',
    'admin_permissions:delete',
  ];
  const seed = (uid: string, grants: string[]) =>
    db.batch([
      db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').bind(uid),
      ...grants.map((grant) =>
        db
          .prepare('INSERT INTO user_permissions(user_uid,permission) VALUES (?,?)')
          .bind(uid, grant),
      ),
    ]);
  const call = async (uid: string | null, path: string, method = 'GET', body?: unknown) =>
    mf.dispatchFetch(`https://backend/api${path}`, {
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

  cases[cases.length] = t.test('admin session exposes only own live admin grants', async () => {
    assert.equal((await call(null, '/admin/session')).status, 401);
    await seed('session-volunteer', ['dispatch:read']);
    await seed('session-admin', ['codes:view', 'dispatch:read']);
    await seed('session-other', all);
    const denied = await call('session-volunteer', '/admin/session');
    assert.equal(denied.status, 403);
    assert.equal(denied.headers.get('cache-control'), 'no-store');
    await assert.rejects(
      db
        .prepare('INSERT INTO user_permissions(user_uid,permission) VALUES (?,?)')
        .bind('session-volunteer', 'unknown:admin')
        .run(),
      /CHECK constraint failed/,
    );
    assert.equal((await call('session-volunteer', '/admin/session')).status, 403);
    assert.deepEqual(await (await call('session-no-grants', '/admin/session')).json(), {
      error: 'forbidden',
    });
    assert.deepEqual(
      (
        await db
          .prepare('SELECT permission FROM user_permissions WHERE user_uid=?')
          .bind('session-no-grants')
          .all()
      ).results,
      [{ permission: 'chat:view' }],
    );
    for (const grant of ['chat:view_all', 'chat:reply', 'chat:delete', 'alert:view']) {
      const uid = `session-${grant}`;
      await seed(uid, [grant]);
      const chatAdmin = await call(uid, '/admin/session');
      assert.equal(chatAdmin.status, 200);
      assert.deepEqual(await chatAdmin.json(), { uid, grants: [grant] });
      await db
        .prepare('DELETE FROM user_permissions WHERE user_uid=? AND permission=?')
        .bind(uid, grant)
        .run();
      assert.equal((await call(uid, '/admin/session')).status, 403);
    }
    const response = await call('session-admin', '/admin/session');
    assert.equal(response.headers.get('cache-control'), 'no-store');
    assert.deepEqual(await response.json(), { uid: 'session-admin', grants: ['codes:view'] });
    assert.equal(
      await db.prepare("SELECT name FROM users WHERE firebase_uid='session-admin'").first('name'),
      'Verified session-admin',
    );
    await db
      .prepare("UPDATE users SET name='Custom profile' WHERE firebase_uid='session-admin'")
      .run();
    await call('session-admin', '/admin/session');
    assert.equal(
      await db.prepare("SELECT name FROM users WHERE firebase_uid='session-admin'").first('name'),
      'Custom profile',
    );
    assert.equal(
      await db
        .prepare("SELECT name FROM users WHERE firebase_uid='session-volunteer'")
        .first('name'),
      null,
    );
    await db.prepare('DELETE FROM user_permissions WHERE user_uid=?').bind('session-admin').run();
    assert.equal((await call('session-admin', '/admin/session')).status, 403);
  });

  cases[cases.length] = t.test(
    'request API validates payloads, isolates ownership and handles concurrent retries',
    async () => {
      assert.equal((await call(null, '/requests')).status, 401);
      const data = { ...request(), reason: 'First line\nSecond line\r\nשלום\tA&B#' };
      for (const reason of ['text\u0000hidden', 'text\u000bhidden', 'text\u007fhidden']) {
        assert.equal(
          (await call('request-owner', '/requests', 'POST', { ...data, reason })).status,
          400,
        );
      }
      assert.equal(
        (await call('request-owner', '/requests', 'POST', { ...data, name: 'First\nLast' })).status,
        400,
      );
      assert.equal(
        (await call('request-owner', '/requests', 'POST', { ...data, status: 'approved' })).status,
        400,
      );
      assert.equal(
        (await call('request-owner', '/requests', 'POST', { ...data, email: 'invalid' })).status,
        400,
      );
      assert.equal(
        (
          await call('request-owner', '/requests', 'POST', {
            ...data,
            email: '<test@example.test>',
          })
        ).status,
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
      const submit = async () => {
        const response = await call('request-owner', '/requests', 'POST', data);
        return { status: response.status, body: await response.json() };
      };
      const submitted = await Promise.all([submit(), submit()]);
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
      const conflict = await call('request-owner', '/requests', 'POST', request());
      assert.equal(conflict.status, 409);
      const conflictBody = await conflict.json();
      const own = (await (await call('request-owner', `/requests/${data.id}`)).json()) as Record<
        string,
        unknown
      >;
      assert.equal(own.state, 'pending');
      assert.equal(own.installation_uid, undefined);
      for (const response of submitted) assert.deepEqual(response.body, own);
      assert.deepEqual(conflictBody, { error: 'active_request_exists', request: own });
      assert.equal(own.reason, data.reason);
      const history = (await (await call('request-owner', '/requests')).json()) as {
        requests: { reason: string }[];
      };
      assert.equal(history.requests[0]!.reason, data.reason);
      assert.equal(own.legacy_record, undefined);
      assert.equal(
        (
          await call('request-owner', `/admin/codes/${data.id}/review`, 'POST', {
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
        `/admin/codes/${data.id}/review`,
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
        (await call('review-admin', `/admin/codes/${data.id}/review`, 'POST', decision)).status,
        200,
      );
      assert.equal(
        (
          await call('review-other', `/admin/codes/${data.id}/review`, 'POST', {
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
      await db.batch(
        ['codes:approve', 'codes:view'].map((grant) =>
          db
            .prepare('DELETE FROM user_permissions WHERE user_uid=? AND permission=?')
            .bind('review-admin', grant),
        ),
      );
      assert.equal((await call('review-admin', '/admin/codes')).status, 403);
      assert.equal(
        (await call('review-admin', `/admin/codes/${data.id}/review`, 'POST', decision)).status,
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
        call('decision-admin', `/admin/codes/${data.id}/review`, 'POST', {
          decision: 'rejected',
          reason: 'Not eligible',
        }),
        call('decision-other', `/admin/codes/${data.id}/review`, 'POST', {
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
      await seed('permission-target', []);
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
      assert.equal((await call('permission-target', '/admin/codes')).status, 200);
      assert.equal((await put('permission-admin', [])).status, 200);
      assert.equal((await call('permission-target', '/admin/codes')).status, 403);
      const detail = (await (
        await call('permission-admin', '/admin/permissions/permission-target')
      ).json()) as {
        uid: string;
        permissions: string[];
        revision: string;
      };
      assert.equal(detail.uid, 'permission-target');
      assert.deepEqual(detail.permissions, []);
      assert.ok(detail.revision);
      await assert.rejects(
        seed('invalid-direct', ['codes:approve']),
        /missing_permission_prerequisite/,
      );
    },
  );
  cases[cases.length] = t.test(
    'admin directory is bounded, grant gated and edits reject stale forms with an atomic audit',
    async () => {
      await seed('directory-reader', ['admin_permissions:view']);
      await seed('directory-editor', all);
      await seed('directory-volunteer', ['dispatch:read']);
      for (let i = 0; i < 105; i++)
        await seed(`directory-target-${String(i).padStart(3, '0')}`, ['codes:view']);
      assert.equal((await call(null, '/admin/permissions')).status, 401);
      assert.equal((await call('directory-volunteer', '/admin/permissions')).status, 403);
      const seen = new Set<string>();
      let next: string | null = null;
      do {
        const response = await call(
          'directory-reader',
          `/admin/permissions${next ? `?after=${encodeURIComponent(next)}` : ''}`,
        );
        assert.equal(response.status, 200);
        assert.equal(response.headers.get('cache-control'), 'no-store');
        const page = (await response.json()) as {
          users: { uid: string; permissions: string[] }[];
          next: string | null;
        };
        assert.ok(page.users.length <= 50);
        for (const row of page.users) {
          assert.ok(Array.isArray(row.permissions));
          assert.ok(!seen.has(row.uid));
          seen.add(row.uid);
        }
        next = page.next;
      } while (next);
      assert.equal([...seen].filter((uid) => uid.startsWith('directory-target-')).length, 105);
      assert.ok(!seen.has('directory-volunteer'));
      const path = '/admin/permissions/directory-target-000';
      const before = (await (await call('directory-editor', path)).json()) as { revision: string };
      const update = { revision: before.revision, permissions: ['codes:view', 'codes:approve'] };
      assert.equal((await call('directory-reader', path, 'PUT', update)).status, 403);
      assert.equal((await call('directory-editor', path, 'PUT', update)).status, 200);
      assert.equal(
        (await call('directory-editor', path, 'PUT', { ...update, permissions: [] })).status,
        409,
      );
      assert.equal(
        await db
          .prepare(
            "SELECT count(*) AS n FROM permission_audit WHERE target_uid='directory-target-000'",
          )
          .first('n'),
        1,
      );
      const current = (await (await call('directory-editor', path)).json()) as { revision: string };
      const competing = await Promise.all([
        call('directory-editor', path, 'PUT', {
          revision: current.revision,
          permissions: ['codes:view'],
        }),
        call('directory-editor', path, 'PUT', { revision: current.revision, permissions: [] }),
      ]);
      assert.deepEqual(
        competing.map((response) => response.status).sort((a, b) => a - b),
        [200, 409],
      );
      await db.prepare("DELETE FROM user_permissions WHERE user_uid='directory-reader'").run();
      assert.equal((await call('directory-reader', path)).status, 403);
      assert.equal(
        (await call('directory-reader', '/admin/permissions?after=directory-target-050')).status,
        403,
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
        call('atomic-admin', `/admin/codes/${data.id}/review`, 'POST', { decision: 'approved' }),
        call('atomic-admin', `/admin/codes/${data.id}/review`, 'POST', { decision: 'approved' }),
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
            await call('atomic-admin', `/admin/codes/${failed.id}/review`, 'POST', {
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
  cases[cases.length] = t.test('profiles are private and cannot assign permissions', async () => {
    assert.equal((await call(null, '/profile')).status, 401);
    assert.deepEqual(await (await call('profile-owner', '/profile')).json(), {
      uid: 'profile-owner',
      name: null,
      email: null,
    });
    const profile = { name: 'Example', email: 'profile@example.test' };
    assert.equal(
      (await call('profile-owner', '/profile', 'PUT', { ...profile, permissions: all })).status,
      400,
    );
    assert.equal((await call('profile-owner', '/profile', 'PUT', profile)).status, 200);
    assert.deepEqual(await (await call('profile-owner', '/profile')).json(), {
      uid: 'profile-owner',
      ...profile,
    });
    assert.deepEqual(await (await call('profile-other', '/profile')).json(), {
      uid: 'profile-other',
      name: null,
      email: null,
    });
    assert.equal((await call('profile-owner', '/admin/codes')).status, 403);
    assert.equal((await call(null, '/profile', 'PATCH', { name: 'Name' })).status, 401);
    for (const payload of [
      { name: '' },
      { name: 'x'.repeat(201) },
      { name: 'a\u0000b' },
      { name: 'Name', uid: 'profile-other' },
      { name: 'Name', email: 'changed@example.test' },
      { name: 'Name', permissions: all },
    ]) {
      assert.equal((await call('profile-owner', '/profile', 'PATCH', payload)).status, 400);
    }
    assert.equal(
      (await call('profile-owner', '/profile', 'PATCH', { name: '  שם חדש  ' })).status,
      200,
    );
    assert.deepEqual(await (await call('profile-owner', '/profile')).json(), {
      uid: 'profile-owner',
      name: 'שם חדש',
      email: profile.email,
    });
    assert.deepEqual(await (await call('profile-other', '/profile')).json(), {
      uid: 'profile-other',
      name: null,
      email: null,
    });
    await seed('profile-admin', all);
    await call('profile-admin', '/profile', 'PATCH', { name: 'Chosen name' });
    await call('profile-admin', '/admin/session');
    assert.equal(
      await db.prepare("SELECT name FROM users WHERE firebase_uid='profile-admin'").first('name'),
      'Chosen name',
    );
    const detail = (await (
      await call('profile-admin', '/admin/permissions/profile-owner')
    ).json()) as { name: string; email: string };
    assert.equal(detail.name, 'שם חדש');
    assert.equal(detail.email, profile.email);
  });

  cases[cases.length] = t.test(
    'device registration supports multiple installations, rotation and owner-only removal',
    async () => {
      const first = crypto.randomUUID();
      const second = crypto.randomUUID();
      const register = (uid: string | null, id: string, token: string) =>
        call(uid, `/devices/${id}`, 'PUT', { token });
      assert.equal((await register(null, first, 'device-token-a')).status, 401);
      assert.equal((await register('device-owner', 'invalid', 'device-token-a')).status, 400);
      assert.equal((await register('device-owner', first, 'with spaces')).status, 400);
      assert.equal((await register('device-owner', first, 'device-token-a')).status, 200);
      assert.equal((await register('device-owner', second, 'device-token-b')).status, 200);
      assert.equal((await register('device-owner', first, 'device-token-a')).status, 200);
      assert.equal((await register('device-attacker', first, 'attacker-token')).status, 409);
      assert.equal(
        (await register('device-attacker', crypto.randomUUID(), 'device-token-a')).status,
        409,
      );
      assert.equal((await register('device-owner', first, 'device-token-b')).status, 409);
      assert.equal(
        await db
          .prepare('SELECT fcm_token FROM user_devices WHERE installation_id=?')
          .bind(first)
          .first('fcm_token'),
        'device-token-a',
      );
      assert.equal((await register('device-owner', first, 'rotated-device-token')).status, 200);
      assert.equal((await call('device-attacker', `/devices/${first}`, 'DELETE')).status, 204);
      assert.equal(
        await db
          .prepare('SELECT count(*) AS n FROM user_devices WHERE user_uid=?')
          .bind('device-owner')
          .first('n'),
        2,
      );
      assert.equal((await call('device-owner', `/devices/${first}`, 'DELETE')).status, 204);
      assert.equal((await call('device-owner', `/devices/${first}`, 'DELETE')).status, 204);
      assert.equal(
        await db
          .prepare('SELECT count(*) AS n FROM user_devices WHERE user_uid=?')
          .bind('device-owner')
          .first('n'),
        1,
      );
      assert.equal(
        (await register('device-next-owner', first, 'rotated-device-token')).status,
        200,
      );
      assert.equal((await call('device-owner', `/devices/${first}`, 'DELETE')).status, 204);
      assert.equal(
        await db
          .prepare('SELECT user_uid FROM user_devices WHERE installation_id=?')
          .bind(first)
          .first('user_uid'),
        'device-next-owner',
      );
    },
  );

  cases[cases.length] = t.test(
    'alert access requires possession to grant and a reviewed explicit removal',
    async () => {
      await seed('alerts-manager', [...all, 'alert:view']);
      await seed('alerts-other', all);
      await seed('alerts-target', []);
      const path = '/admin/permissions/alerts-target';
      const grant = { permissions: ['chat:view', 'alert:view'] };
      assert.equal((await call('alerts-other', path, 'PUT', grant)).status, 403);
      assert.equal((await call('alerts-manager', path, 'PUT', grant)).status, 200);
      const detail = (await (await call('alerts-manager', path)).json()) as {
        revision: string;
        permissions: string[];
      };
      assert.deepEqual(detail.permissions, ['alert:view', 'chat:view']);
      const resolve = { permissions: ['alert:resolve', ...grant.permissions] };
      assert.equal(
        (await call('alerts-manager', path, 'PUT', { permissions: ['alert:resolve'] })).status,
        400,
      );
      assert.equal((await call('alerts-manager', path, 'PUT', resolve)).status, 403);
      await db
        .prepare("INSERT INTO user_permissions VALUES('alerts-manager','alert:resolve')")
        .run();
      const added = await call('alerts-manager', path, 'PUT', resolve);
      assert.equal(added.status, 200);
      const { revision } = (await added.json()) as { revision: string };
      assert.equal((await call('alerts-manager', path, 'PUT', { ...grant, revision })).status, 409);
      assert.equal(
        (
          await call('alerts-manager', path, 'PUT', {
            ...grant,
            revision: detail.revision,
            revoke_alert_resolve: true,
          })
        ).status,
        409,
      );
      assert.deepEqual(await (await call('alerts-target', '/admin/session')).json(), {
        uid: 'alerts-target',
        grants: ['alert:resolve', 'alert:view'],
      });
      const edit = {
        revision,
        permissions: ['chat:view', 'codes:view'],
        revoke_alert_resolve: true,
      };
      assert.equal((await call('alerts-manager', path, 'PUT', edit)).status, 409);
      assert.equal((await call('alerts-target', '/admin/session')).status, 200);
      assert.equal(
        (await call('alerts-manager', path, 'PUT', { ...edit, revoke_alert_view: true })).status,
        200,
      );
      const { results } = await db
        .prepare(
          "SELECT previous_permissions,permissions FROM permission_audit WHERE target_uid='alerts-target'",
        )
        .all();
      assert.equal(results.length, 3);
      assert.ok(
        results.some(
          (r) =>
            String(r.previous_permissions).includes('alert:view') &&
            String(r.previous_permissions).includes('alert:resolve') &&
            !String(r.permissions).includes('alert:view'),
        ),
      );
      assert.deepEqual(await (await call('alerts-target', '/admin/session')).json(), {
        uid: 'alerts-target',
        grants: ['codes:view'],
      });
    },
  );
  cases[cases.length] = t.test(
    'normalized grants enforce prerequisites and roll back a failed replacement',
    async () => {
      await seed('grant-admin', all);
      await seed('grant-target', []);
      const put = (permissions: string[]) =>
        call('grant-admin', '/admin/permissions/grant-target', 'PUT', { permissions });
      await db
        .prepare(`CREATE TRIGGER fail_grant BEFORE INSERT ON user_permissions
      WHEN NEW.user_uid='grant-target' AND NEW.permission='codes:approve'
      BEGIN SELECT RAISE(ABORT, 'injected_failure'); END`)
        .run();
      try {
        assert.equal((await put(['codes:approve', 'codes:view'])).status, 500);
        assert.equal(
          await db
            .prepare("SELECT count(*) AS n FROM user_permissions WHERE user_uid='grant-target'")
            .first('n'),
          1,
        );
        assert.equal(
          await db
            .prepare("SELECT permissions_revision FROM users WHERE firebase_uid='grant-target'")
            .first('permissions_revision'),
          '',
        );
      } finally {
        await db.prepare('DROP TRIGGER fail_grant').run();
      }
      assert.equal((await put([...all].reverse())).status, 200);
      await assert.rejects(
        db
          .prepare(
            "DELETE FROM user_permissions WHERE user_uid='grant-target' AND permission='codes:view'",
          )
          .run(),
        /missing_permission_prerequisite/,
      );
      await assert.rejects(
        db
          .prepare(
            "UPDATE user_permissions SET permission='codes:view' WHERE user_uid='grant-target' AND permission='codes:approve'",
          )
          .run(),
        /replace_permission/,
      );
      assert.equal((await put([])).status, 200);
      assert.equal(
        await db
          .prepare("SELECT count(*) AS n FROM user_permissions WHERE user_uid='grant-target'")
          .first('n'),
        0,
      );
    },
  );
  cases[cases.length] = t.test(
    'grant checks require all permissions and observe removal without a cache',
    async () => {
      await seed('multi-grant-user', ['codes:view', 'codes:approve']);
      await requireGrant(db, 'multi-grant-user', 'codes:view');
      await requireGrant(db, 'multi-grant-user', 'codes:view', 'codes:approve');
      await requireGrant(db, 'multi-grant-user', 'codes:view', 'codes:view');
      await assert.rejects(
        requireGrant(db, 'multi-grant-user', 'codes:view', 'admin_permissions:view'),
        { status: 403 },
      );
      await assert.rejects(requireGrant(db, 'unknown-grant-user', 'codes:view'), { status: 403 });
      await db
        .prepare(
          "DELETE FROM user_permissions WHERE user_uid='multi-grant-user' AND permission='codes:approve'",
        )
        .run();
      await assert.rejects(requireGrant(db, 'multi-grant-user', 'codes:view', 'codes:approve'), {
        status: 403,
      });
      await requireGrant(db, 'multi-grant-user', 'codes:view');
    },
  );
  await Promise.all(cases);
}
