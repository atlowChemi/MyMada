import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { activationKeys, decrypt } from '@mymada/delivery/activation';
import { deliverEmail } from '@mymada/delivery';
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
      // A previous authenticated visit can create the ordinary account before redemption.
      assert.equal(
        (
          await mf.dispatchFetch('https://backend/api/profile', {
            headers: { authorization: `Bearer ${await token(row.recipient)}` },
          })
        ).status,
        200,
      );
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
    'same-email invitations share an unusable pending identity and concurrent acceptance preserves its ID',
    async () => {
      const recipient = `pending-${crypto.randomUUID()}`;
      const [first, second] = await Promise.all([
        create(recipient),
        create(recipient, ['codes:view', 'codes:approve']),
      ]);
      const pendingUser = await db
        .prepare("SELECT * FROM users WHERE state='pending' AND invited_email=?")
        .bind(first.body.email)
        .first<{ id: string; firebase_uid: string | null }>();
      assert.ok(pendingUser);
      assert.equal(pendingUser.firebase_uid, null);
      assert.equal(
        await db
          .prepare('SELECT count(*) n FROM user_permissions WHERE user_uid=?')
          .bind(pendingUser.id)
          .first('n'),
        0,
      );
      await assert.rejects(
        db
          .prepare("INSERT INTO user_permissions VALUES (?,'chat:view')")
          .bind(pendingUser.id)
          .run(),
        /active_user_required/,
      );
      const linkIds = await db
        .prepare('SELECT DISTINCT user_id FROM admin_invitations WHERE id IN (?,?)')
        .bind(first.id, second.id)
        .all();
      assert.deepEqual(
        linkIds.results.map((r) => r.user_id),
        [pendingUser.id],
      );
      const accepted = await Promise.all(
        [first, second].map((row) => call(recipient, `/${row.id}/accept`, { token: row.token })),
      );
      assert.deepEqual(
        accepted.map((r) => r.status),
        [200, 200],
      );
      const active = await db
        .prepare('SELECT id,state FROM users WHERE firebase_uid=?')
        .bind(recipient)
        .first();
      assert.equal(active!.id, pendingUser.id);
      assert.equal(active!.state, 'active');
      const granted = await db
        .prepare('SELECT permission FROM user_permissions WHERE user_uid=? ORDER BY permission')
        .bind(recipient)
        .all();
      assert.deepEqual(
        granted.results.map((r) => r.permission),
        ['chat:view', 'codes:approve', 'codes:view'],
      );
      assert.equal(
        await db
          .prepare(
            'SELECT count(*) n FROM user_identity_audit WHERE firebase_uid=? AND source_id=target_id',
          )
          .bind(recipient)
          .first('n'),
        2,
      );
      assert.equal(
        (await call(recipient, `/${first.id}/accept`, { token: first.token })).status,
        409,
      );
    },
  );

  await t.test(
    'existing accounts keep identity and ownership while pending aliases reconcile only with a valid token',
    async () => {
      const recipient = `existing-${crypto.randomUUID()}`;
      const email = `${recipient}@example.test`;
      await db
        .prepare('INSERT INTO users(firebase_uid,name,email) VALUES (?,?,?)')
        .bind(recipient, 'Keep my name', 'editable@example.test')
        .run();
      const originalId = await db
        .prepare('SELECT id FROM users WHERE firebase_uid=?')
        .bind(recipient)
        .first('id');
      await db.batch([
        db.prepare("INSERT INTO user_permissions VALUES (?,'dispatch:read')").bind(recipient),
        db
          .prepare(
            'INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES (?,?,?,1)',
          )
          .bind(recipient, crypto.randomUUID(), `token-${recipient}`),
        db
          .prepare('INSERT INTO chat_rooms(id,owner_uid,created_at) VALUES (?,?,1)')
          .bind(`installation:${recipient}`, recipient),
      ]);
      const first = await create(recipient);
      const second = await create(recipient);
      const sourceId = await db
        .prepare("SELECT id FROM users WHERE state='pending' AND invited_email=?")
        .bind(email)
        .first('id');
      assert.notEqual(sourceId, originalId);
      const before = await db
        .prepare('SELECT * FROM users WHERE firebase_uid=?')
        .bind(recipient)
        .first();
      assert.equal(before!.state, 'active');
      // Matching editable profile email cannot claim this identity or its invitations.
      const attacker = `attacker-${crypto.randomUUID()}`;
      await db
        .prepare('INSERT INTO users(firebase_uid,email) VALUES (?,?)')
        .bind(attacker, email)
        .run();
      assert.equal(
        (await call(attacker, `/${first.id}/accept`, { token: first.token })).status,
        409,
      );
      assert.equal(
        (await call(recipient, `/${first.id}/accept`, { token: first.token })).status,
        200,
      );
      const after = await db
        .prepare('SELECT * FROM users WHERE firebase_uid=?')
        .bind(recipient)
        .first();
      assert.equal(after!.id, originalId);
      assert.equal(after!.name, before!.name);
      assert.equal(after!.email, before!.email);
      assert.equal(
        await db.prepare('SELECT count(*) n FROM users WHERE id=?').bind(sourceId).first('n'),
        0,
      );
      assert.equal(
        await db
          .prepare('SELECT user_id FROM admin_invitations WHERE id=?')
          .bind(second.id)
          .first('user_id'),
        originalId,
      );
      assert.equal(
        await db
          .prepare('SELECT count(*) n FROM user_devices WHERE user_uid=?')
          .bind(recipient)
          .first('n'),
        1,
      );
      assert.equal(
        await db
          .prepare('SELECT owner_uid FROM chat_rooms WHERE id=?')
          .bind(`installation:${recipient}`)
          .first('owner_uid'),
        recipient,
      );
      assert.equal(
        await db
          .prepare(
            "SELECT count(*) n FROM user_permissions WHERE user_uid=? AND permission='dispatch:read'",
          )
          .bind(recipient)
          .first('n'),
        1,
      );
      const audit = await db
        .prepare('SELECT source_id,target_id FROM user_identity_audit WHERE invitation_id=?')
        .bind(first.id)
        .first();
      assert.equal(audit!.source_id, sourceId);
      assert.equal(audit!.target_id, originalId);
      assert.equal(
        (await call(recipient, `/${second.id}/accept`, { token: second.token })).status,
        200,
      );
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
      assert.equal(
        await db.prepare('SELECT id FROM users WHERE firebase_uid=?').bind(row.recipient).first(),
        null,
      );
      assert.equal(
        await db
          .prepare(
            'SELECT state FROM users WHERE id=(SELECT user_id FROM admin_invitations WHERE id=?)',
          )
          .bind(row.id)
          .first('state'),
        'pending',
      );
      assert.equal(
        await db
          .prepare('SELECT count(*) n FROM user_identity_audit WHERE invitation_id=?')
          .bind(row.id)
          .first('n'),
        0,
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
