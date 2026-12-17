import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { activationKeys, decrypt } from '../src/activation.ts';
import { deliverEmail } from '../src/delivery.ts';
import { invitationEmail } from '../src/admin/invitations.ts';
import type { ApiBindings } from '../src/http.ts';

export async function testInvitations(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string, time?: number, overrides?: Record<string, unknown>) => Promise<string>,
  accounts: { disabled: Set<string>; revoked: Map<string, number>; serviceAccount: string },
) {
  const db = await mf.getD1Database('DB');
  const manager = 'invite-manager';
  const grants = [
    'codes:view',
    'codes:approve',
    'admin_permissions:view',
    'admin_permissions:add',
    'admin_permissions:delete',
    'admin_permissions:invite',
  ];
  await db.batch([
    db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').bind(manager),
    ...grants.map((g) =>
      db.prepare('INSERT INTO user_permissions(user_uid,permission) VALUES (?,?)').bind(manager, g),
    ),
  ]);
  const env: ApiBindings = {
    DB: db,
    FIREBASE_PROJECT_ID: 'test-project',
    FIREBASE_SERVICE_ACCOUNT: accounts.serviceAccount,
    ACTIVATION_KEY: btoa(String.fromCharCode(...new Uint8Array(32).fill(7))),
    RESEND_API_KEY: 'test-resend',
    ADMIN_INVITATION_LINK_URL: 'https://backend/admin-invite',
  };
  const keys = await activationKeys(env.ACTIVATION_KEY);
  const call = async (
    uid: string | null,
    suffix = '',
    body?: unknown,
    claims?: Record<string, unknown>,
  ) =>
    mf.dispatchFetch(`https://backend/api/admin/invitations${suffix}`, {
      method: body === undefined ? 'GET' : 'POST',
      headers: {
        'content-type': 'application/json',
        ...(uid ? { authorization: `Bearer ${await token(uid, undefined, claims)}` } : {}),
      },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    });
  const secret = async (id: string) => {
    const encrypted = await db
      .prepare('SELECT encrypted_payload FROM invitation_emails WHERE request_id=?')
      .bind(id)
      .first<string>('encrypted_payload');
    const payload = await decrypt(keys.aes, id, encrypted!);
    const message = JSON.parse(payload.message!) as { text: string };
    const link = message.text.match(/https:\/\/backend\/admin-invite#[^\s]+/)![0];
    return {
      token: new URLSearchParams(new URL(link).hash.slice(1)).get('token')!,
      link,
      encrypted,
    };
  };
  const create = async (
    recipient = `invitee-${crypto.randomUUID()}`,
    permissions = ['codes:view'],
  ) => {
    const id = crypto.randomUUID();
    const body = { id, email: `${recipient}@example.test`, permissions };
    assert.equal((await call(manager, '', body)).status, 202);
    return { id, recipient, body, ...(await secret(id)) };
  };
  await t.test(
    'invitation boundaries, schema, normalization and no preexisting account requirement',
    async () => {
      assert.equal(invitationEmail(' Name+tag@EXAMPLE.TEST '), 'Name+tag@example.test');
      assert.notEqual(invitationEmail('a.b@example.test'), invitationEmail('ab@example.test'));
      assert.notEqual(invitationEmail('Name@example.test'), invitationEmail('name@example.test'));
      assert.equal((await call(null)).status, 401);
      assert.equal((await call('invite-stranger')).status, 403);
      const body = {
        id: crypto.randomUUID(),
        email: 'new@example.test',
        permissions: ['codes:view'],
      };
      assert.equal((await call('invite-stranger', '', body)).status, 403);
      for (const changes of [
        { email: 'a\nb@example.test' },
        { email: 'a..b@example.test' },
        { permissions: [] },
        { permissions: ['dispatch:read'] },
        { permissions: ['codes:approve'] },
        { permissions: ['codes:view', 'codes:view'] },
        { uid: 'forged' },
      ])
        assert.equal((await call(manager, '', { ...body, ...changes })).status, 400);
      assert.equal(
        (await call(manager, '', { ...body, permissions: ['chat:delete'] })).status,
        403,
      );
      const row = await create();
      assert.equal(
        await db
          .prepare('SELECT firebase_uid FROM users WHERE firebase_uid=?')
          .bind(row.recipient)
          .first(),
        null,
      );
      assert.equal((await call(manager, '', row.body)).status, 202);
      assert.equal(
        (await call(manager, '', { ...row.body, email: 'changed@example.test' })).status,
        409,
      );
      const response = await call(manager);
      assert.equal(response.headers.get('cache-control'), 'no-store');
      const directory = await response.text();
      for (const privateValue of [row.token, 'token_verifier', 'encrypted_payload'])
        assert.ok(!directory.includes(privateValue));
      const landing = await mf.dispatchFetch(row.link);
      assert.equal(landing.headers.get('referrer-policy'), 'no-referrer');
      assert.match(await landing.text(), /not installed/);
      assert.equal(
        await db
          .prepare('SELECT accepted_at FROM admin_invitations WHERE id=?')
          .bind(row.id)
          .first('accepted_at'),
        null,
      );
    },
  );
  await t.test(
    'verified matching Google identity only, concurrent single use, existing grants and atomic audit',
    async () => {
      const row = await create(undefined, ['codes:view', 'codes:approve']);
      const path = `/${row.id}/accept`,
        body = { token: row.token };
      assert.equal((await call(null, path, body)).status, 401);
      assert.equal((await call('wrong-email', path, body)).status, 409);
      assert.equal((await call(row.recipient, path, body, { email_verified: false })).status, 403);
      assert.equal(
        (await call(row.recipient, path, body, { firebase: { sign_in_provider: 'password' } }))
          .status,
        403,
      );
      assert.equal((await call(row.recipient, path, { ...body, permissions: grants })).status, 400);
      assert.equal((await call(row.recipient, path, { token: 'x'.repeat(43) })).status, 409);
      await db
        .prepare("INSERT INTO user_permissions(user_uid,permission) VALUES (?,'dispatch:read')")
        .bind(row.recipient)
        .run();
      const results = await Promise.all([
        call(row.recipient, path, body),
        call(row.recipient, path, body),
      ]);
      assert.deepEqual(
        results.map((r) => r.status).sort((a, b) => a - b),
        [200, 409],
      );
      assert.equal((await call(row.recipient, path, body)).status, 409);
      const audit = await db
        .prepare('SELECT * FROM permission_audit WHERE target_uid=?')
        .bind(row.recipient)
        .all();
      assert.equal(audit.results.length, 1);
      assert.equal(audit.results[0]!.actor_uid, manager);
      assert.ok(
        JSON.parse(audit.results[0]!.previous_permissions as string).includes('dispatch:read'),
      );
      assert.ok(JSON.parse(audit.results[0]!.permissions as string).includes('dispatch:read'));
      assert.ok(JSON.parse(audit.results[0]!.permissions as string).includes('codes:approve'));
      assert.equal(
        (
          await mf.dispatchFetch('https://backend/api/admin/session', {
            headers: { authorization: `Bearer ${await token(row.recipient)}` },
          })
        ).status,
        200,
      );
      const self = await create(manager);
      assert.equal((await call(manager, `/${self.id}/accept`, { token: self.token })).status, 403);
    },
  );
  await t.test(
    'acceptance rejects expiry, revocation, disabled/revoked inviter and lost live grant authority',
    async () => {
      for (const mode of ['expired', 'revoked', 'disabled', 'tokens', 'grant']) {
        const row = await create();
        if (mode === 'expired')
          await db
            .prepare('UPDATE admin_invitations SET expires_at=0 WHERE id=?')
            .bind(row.id)
            .run();
        if (mode === 'revoked')
          assert.equal((await call(manager, `/${row.id}/revoke`, {})).status, 200);
        if (mode === 'disabled') accounts.disabled.add(manager);
        if (mode === 'tokens') accounts.revoked.set(manager, Math.floor(Date.now() / 1000));
        if (mode === 'grant')
          await db
            .prepare(
              "DELETE FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:invite'",
            )
            .bind(manager)
            .run();
        assert.notEqual(
          (await call(row.recipient, `/${row.id}/accept`, { token: row.token })).status,
          200,
        );
        assert.equal(
          await db
            .prepare('SELECT accepted_at FROM admin_invitations WHERE id=?')
            .bind(row.id)
            .first('accepted_at'),
          null,
        );
        accounts.disabled.delete(manager);
        accounts.revoked.delete(manager);
        if (mode === 'grant')
          await db
            .prepare(
              "INSERT INTO user_permissions(user_uid,permission) VALUES (?,'admin_permissions:invite')",
            )
            .bind(manager)
            .run();
      }
    },
  );
  await t.test(
    'resend rotates secrets once, provider retry freezes bytes and explicit resend changes idempotency key',
    async () => {
      const row = await create();
      const deliveries: { key: string; body: string }[] = [];
      const fetcher: typeof fetch = async (_url, init) => {
        deliveries.push({
          key: new Headers(init?.headers).get('idempotency-key')!,
          body: init?.body as string,
        });
        return Response.json({ error: 'not logged' }, { status: 503 });
      };
      await deliverEmail(env, row.id, fetcher, { invitation: true });
      await db
        .prepare('UPDATE invitation_emails SET next_attempt_at=0 WHERE request_id=?')
        .bind(row.id)
        .run();
      await deliverEmail(env, row.id, fetcher, { invitation: true });
      assert.deepEqual(deliveries[0], deliveries[1]);
      const op = { id: crypto.randomUUID() };
      assert.equal((await call(manager, `/${row.id}/resend`, op)).status, 409);
      await db
        .prepare('UPDATE invitation_emails SET queued_at=0 WHERE request_id=?')
        .bind(row.id)
        .run();
      assert.equal((await call(manager, `/${row.id}/resend`, op)).status, 202);
      const next = await secret(row.id);
      assert.notEqual(next.token, row.token);
      assert.equal((await call(manager, `/${row.id}/resend`, op)).status, 202);
      assert.equal((await secret(row.id)).token, next.token);
      assert.equal(
        (await call(row.recipient, `/${row.id}/accept`, { token: row.token })).status,
        409,
      );
      await deliverEmail(env, row.id, fetcher, { invitation: true });
      assert.notEqual(deliveries[0]!.key, deliveries[2]!.key);
      assert.notEqual(deliveries[0]!.body, deliveries[2]!.body);
      assert.equal((await call(manager, `/${row.id}/revoke`, {})).status, 200);
      await db
        .prepare('UPDATE invitation_emails SET next_attempt_at=0 WHERE request_id=?')
        .bind(row.id)
        .run();
      await deliverEmail(env, row.id, fetcher, { invitation: true });
      assert.equal(deliveries.length, 3);
      assert.equal(
        (await call(row.recipient, `/${row.id}/accept`, { token: next.token })).status,
        409,
      );
    },
  );
  await t.test('audit failure rolls back acceptance and all grants', async () => {
    const row = await create();
    await db
      .prepare(`CREATE TRIGGER invitation_test_failure BEFORE INSERT ON permission_audit
      BEGIN SELECT RAISE(ABORT,'test failure'); END`)
      .run();
    try {
      assert.equal(
        (await call(row.recipient, `/${row.id}/accept`, { token: row.token })).status,
        500,
      );
      assert.equal(
        await db
          .prepare('SELECT accepted_at FROM admin_invitations WHERE id=?')
          .bind(row.id)
          .first('accepted_at'),
        null,
      );
      assert.equal(
        await db
          .prepare("SELECT 1 FROM user_permissions WHERE user_uid=? AND permission='codes:view'")
          .bind(row.recipient)
          .first(),
        null,
      );
    } finally {
      await db.prepare('DROP TRIGGER invitation_test_failure').run();
    }
    assert.equal(
      (await call(row.recipient, `/${row.id}/accept`, { token: row.token })).status,
      200,
    );
  });
  await t.test(
    'invite is separate from add, delegable only when held and protected by view prerequisite',
    async () => {
      await db
        .prepare(
          "DELETE FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:invite'",
        )
        .bind(manager)
        .run();
      const body = {
        id: crypto.randomUUID(),
        email: 'next@example.test',
        permissions: ['codes:view'],
      };
      assert.equal((await call(manager, '', body)).status, 403);
      await db
        .prepare(
          "INSERT INTO user_permissions(user_uid,permission) VALUES (?,'admin_permissions:invite')",
        )
        .bind(manager)
        .run();
      await db
        .prepare(
          "DELETE FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:add'",
        )
        .bind(manager)
        .run();
      const row = await create(undefined, ['admin_permissions:view', 'admin_permissions:invite']);
      assert.equal(
        (await call(row.recipient, `/${row.id}/accept`, { token: row.token })).status,
        200,
      );
      const session = await mf.dispatchFetch('https://backend/api/admin/session', {
        headers: { authorization: `Bearer ${await token(row.recipient)}` },
      });
      const result = (await session.json()) as { grants: string[] };
      assert.ok(result.grants.includes('admin_permissions:invite'));
      await assert.rejects(
        db
          .prepare(
            "DELETE FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:view'",
          )
          .bind(row.recipient)
          .run(),
        /missing_permission_prerequisite/,
      );
      await db
        .prepare(
          "INSERT INTO user_permissions(user_uid,permission) VALUES (?,'admin_permissions:add')",
        )
        .bind(manager)
        .run();
    },
  );
}
