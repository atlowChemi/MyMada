import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';

export async function testUsers(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
) {
  await t.test(
    'users feed bounds pending identities and active accounts, filters history and rejects private cursors',
    async () => {
      const db = await mf.getD1Database('DB');
      const actor = 'directory-manager';
      await db.batch([
        db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').bind(actor),
        db.prepare("INSERT INTO user_permissions VALUES (?,'admin_permissions:view')").bind(actor),
      ]);
      const now = Date.now();
      const ids: string[] = [];
      for (let n = 0; n < 60; n++) {
        const id = crypto.randomUUID();
        ids.push(id);
        const email = `directory-${String(n).padStart(3, '0')}@example.test`;
        await db.batch([
          db
            .prepare('INSERT INTO users(firebase_uid,name,email) VALUES (?,?,?)')
            .bind(`directory-${n}`, email, email),
          db.prepare("INSERT INTO user_permissions VALUES (?,'codes:view')").bind(`directory-${n}`),
          db
            .prepare(`INSERT INTO admin_invitations
          (id,email,inviter_uid,inviter_auth_time,permissions,token_verifier,created_at,expires_at,revision,accepted_at,revoked_at)
          VALUES (?,?,?,0,'["codes:view"]',?,?,?,?,?,?)`)
            .bind(
              id,
              email,
              actor,
              'a'.repeat(64),
              now,
              n % 4 === 2 ? now - 1 : now + 3600000,
              id,
              n % 4 === 1 ? now : null,
              n % 4 === 3 ? now : null,
            ),
          db
            .prepare(
              'INSERT INTO invitation_emails(request_id,encrypted_payload,created_at,queued_at) VALUES (?,?,?,?)',
            )
            .bind(id, 'private-payload', now, now),
        ]);
      }
      const call = async (query = '', uid: string | null = actor) =>
        mf.dispatchFetch(`https://backend/api/admin/users${query}`, {
          headers: uid ? { authorization: `Bearer ${await token(uid)}` } : {},
        });
      assert.equal((await call('', null)).status, 401);
      assert.equal((await call('', 'directory-outsider')).status, 403);
      assert.equal((await call('?filter=invented')).status, 400);
      for (const after of ['', 'null', '{}', '"x"']) {
        assert.equal((await call(`?after=${encodeURIComponent(after)}`)).status, 400);
      }
      type Entry = {
        user_id: string;
        user_state: string;
        kind: string;
        user?: { uid: string };
        invitation?: { id: string; status: string };
      };
      type Page = { entries: Entry[]; next: string | null; actor_permissions: string[] };
      const firstResponse = await call();
      assert.equal(firstResponse.headers.get('cache-control'), 'no-store');
      const first = (await firstResponse.json()) as Page;
      assert.deepEqual(first.actor_permissions, ['admin_permissions:view', 'chat:view']);
      assert.equal(first.entries.length, 50);
      const seen = new Set<string>();
      const seenUsers = new Set<string>();
      let page = first;
      let pages = 0;
      do {
        assert.ok(++pages < 20);
        assert.ok(page.entries.length <= 50);
        for (const entry of page.entries) {
          assert.ok(!seenUsers.has(entry.user_id), 'All has one entry per internal user');
          seenUsers.add(entry.user_id);
          assert.equal(entry.user_state, entry.kind === 'user' ? 'active' : 'pending');
          const key = `${entry.kind}:${entry.user?.uid ?? entry.invitation?.id}`;
          assert.ok(!seen.has(key));
          seen.add(key);
          assert.ok(!JSON.stringify(entry).includes('token_verifier'));
          assert.ok(!JSON.stringify(entry).includes('encrypted_payload'));
        }
        if (!page.next) break;
        const response = await call(`?after=${encodeURIComponent(page.next)}`);
        assert.equal(response.status, 200);
        page = (await response.json()) as Page;
      } while (page.entries.length > 0);
      for (let n = 0; n < 60; n++) {
        assert.ok(seen.has(`user:directory-${n}`));
        assert.ok(seen.has(`invitation:${ids[n]}`));
      }
      for (const filter of ['users', 'pending', 'accepted', 'expired', 'revoked']) {
        const response = await call(`?filter=${filter}`);
        assert.equal(response.status, 200);
        const filtered = (await response.json()) as Page;
        assert.ok(filtered.entries.length > 0);
        assert.ok(
          filtered.entries.every((e) =>
            filter === 'users' ? e.kind === 'user' : e.invitation?.status === filter,
          ),
        );
      }
      assert.equal(
        (await call(`?filter=pending&after=${encodeURIComponent(first.next!)}`)).status,
        400,
      );
      await db.prepare("UPDATE users SET name='renamed' WHERE firebase_uid='directory-0'").run();
      assert.equal((await call(`?after=${encodeURIComponent(first.next!)}`)).status, 200);
      const fresh = (await (await call()).json()) as Page;
      await db
        .prepare('UPDATE admin_invitations SET revoked_at=? WHERE id=?')
        .bind(now, ids[0])
        .run();
      assert.equal((await call(`?after=${encodeURIComponent(fresh.next!)}`)).status, 200);
      const detail = await mf.dispatchFetch(`https://backend/api/admin/invitations/${ids[0]}`, {
        headers: { authorization: `Bearer ${await token(actor)}` },
      });
      assert.equal(detail.status, 200);
      assert.equal(((await detail.json()) as { status: string }).status, 'revoked');
      await db
        .prepare(
          "DELETE FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:view'",
        )
        .bind(actor)
        .run();
      assert.equal((await call()).status, 403);
      assert.equal(
        (
          await mf.dispatchFetch(`https://backend/api/admin/invitations/${ids[0]}`, {
            headers: { authorization: `Bearer ${await token(actor)}` },
          })
        ).status,
        403,
      );
    },
  );
}
