import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { dispatchRegions } from '../src/dispatch-config.ts';

export async function testDispatch(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
) {
  await t.test(
    'private dispatch configuration authorizes before conditional delivery',
    async () => {
      const db = await mf.getD1Database('DB');
      const bucket = await mf.getR2Bucket('DISPATCH_CONFIG');
      const call = async (uid: string | null, etag?: string) =>
        mf.dispatchFetch('https://backend/api/dispatch/configuration', {
          headers: {
            ...(uid ? { authorization: `Bearer ${await token(uid)}` } : {}),
            ...(etag ? { 'if-none-match': etag } : {}),
          },
        });
      assert.equal((await call(null)).status, 401);
      assert.equal((await call('dispatch-owner')).status, 403);
      const id = crypto.randomUUID();
      const now = Date.now();
      await db
        .prepare(`INSERT INTO access_requests
      (id, installation_uid, name, email, reason, status, created_at)
      VALUES (?, 'dispatch-owner', 'Fixture', 'fixture@example.test', 'Fixture', 'pending', ?)`)
        .bind(id, now)
        .run();
      assert.equal((await call('dispatch-owner')).status, 403);
      await db
        .prepare(`UPDATE access_requests SET status='approved', reviewed_by='fixture-admin',
      reviewed_at=?, issued_at=?, expires_at=? WHERE id=?`)
        .bind(now, now, now + 259200000, id)
        .run();
      assert.equal((await call('dispatch-owner')).status, 403);
      await db.prepare('UPDATE access_requests SET activated_at=? WHERE id=?').bind(now, id).run();
      assert.equal((await call('dispatch-owner')).status, 503);
      const fixture = {
        version: 1,
        phones: Object.fromEntries(dispatchRegions.map((region) => [region, '+12025550100'])),
      };
      await bucket.put('dispatch-v1.json', JSON.stringify(fixture));
      const first = await call('dispatch-owner');
      assert.equal(first.status, 200);
      assert.deepEqual(await first.json(), fixture);
      assert.equal(first.headers.get('cache-control'), 'private, no-cache');
      assert.equal(first.headers.get('vary'), 'Authorization');
      const etag = first.headers.get('etag')!;
      assert.ok(etag);
      for (const match of [etag, `W/${etag}`, `"unrelated", ${etag}`, '*']) {
        const unchanged = await call('dispatch-owner', match);
        assert.equal(unchanged.status, 304);
        assert.equal(await unchanged.text(), '');
        assert.equal(unchanged.headers.get('etag'), etag);
      }
      assert.equal((await call(null, etag)).status, 401);
      assert.equal((await call('dispatch-other', etag)).status, 403);
      const grant = async (uid: string | null, body: unknown) =>
        mf.dispatchFetch('https://backend/api/dispatch/access', {
          method: 'POST',
          headers: {
            'content-type': 'application/json',
            ...(uid ? { authorization: `Bearer ${await token(uid)}` } : {}),
          },
          body: JSON.stringify(body),
        });
      assert.equal((await grant(null, { volunteer: true })).status, 401);
      for (const body of [
        {},
        { volunteer: false },
        { volunteer: 'true' },
        { volunteer: true, uid: 'dispatch-owner' },
      ]) {
        assert.equal((await grant('dispatch-new-volunteer', body)).status, 400);
      }
      assert.equal((await call('dispatch-new-volunteer', etag)).status, 403);
      const revision = () =>
        db
          .prepare(
            "SELECT permissions_revision FROM users WHERE firebase_uid='dispatch-new-volunteer'",
          )
          .first<string>('permissions_revision');
      const before = await revision();
      assert.deepEqual(
        await Promise.all([
          grant('dispatch-new-volunteer', { volunteer: true }),
          grant('dispatch-new-volunteer', { volunteer: true }),
        ]).then((responses) => responses.map((r) => r.status)),
        [204, 204],
      );
      const granted = await revision();
      assert.notEqual(granted, before);
      assert.equal((await grant('dispatch-new-volunteer', { volunteer: true })).status, 204);
      assert.equal(await revision(), granted);
      assert.equal((await call('dispatch-new-volunteer', etag)).status, 304);
      assert.equal((await call('dispatch-other', etag)).status, 403);
      assert.equal(
        (await db
          .prepare('SELECT count(*) AS n FROM user_permissions WHERE user_uid=?')
          .bind('dispatch-new-volunteer')
          .first())!.n,
        2,
      );
      assert.equal(
        (await db
          .prepare('SELECT count(*) AS n FROM access_requests WHERE installation_uid=?')
          .bind('dispatch-new-volunteer')
          .first())!.n,
        0,
      );
      assert.deepEqual(
        await db
          .prepare('SELECT permission FROM user_permissions WHERE user_uid=? ORDER BY permission')
          .bind('dispatch-new-volunteer')
          .all()
          .then((r) => r.results),
        [{ permission: 'chat:view' }, { permission: 'dispatch:read' }],
      );
      await db
        .prepare("DELETE FROM user_permissions WHERE user_uid=? AND permission='dispatch:read'")
        .bind('dispatch-new-volunteer')
        .run();
      assert.equal((await call('dispatch-new-volunteer', etag)).status, 403);
      const updated = { ...fixture, phones: { ...fixture.phones, dan: '+12025550101' } };
      await bucket.put('dispatch-v1.json', JSON.stringify(updated));
      const changed = await call('dispatch-owner', etag);
      assert.equal(changed.status, 200);
      assert.notEqual(changed.headers.get('etag'), etag);
      assert.deepEqual(await changed.json(), updated);
      const reordered = {
        ...fixture,
        phones: Object.fromEntries(Object.entries(fixture.phones).reverse()),
      };
      await bucket.put('dispatch-v1.json', JSON.stringify(reordered));
      assert.deepEqual(await (await call('dispatch-owner')).json(), fixture);
      for (const invalid of [
        '{',
        'null',
        '[]',
        'x'.repeat(8193),
        JSON.stringify({ ...fixture, version: 2 }),
        JSON.stringify({ ...fixture, phones: Object.values(fixture.phones) }),
        JSON.stringify({ ...fixture, phones: { ...fixture.phones, dan: undefined } }),
        JSON.stringify({ ...fixture, phones: { ...fixture.phones, unknown: '+12025550100' } }),
        JSON.stringify({
          ...fixture,
          phones: { ...fixture.phones, dan: undefined, typo: '+12025550100' },
        }),
        JSON.stringify({ ...fixture, phones: { ...fixture.phones, dan: 'sms:+12025550100' } }),
        JSON.stringify({ ...fixture, phones: { ...fixture.phones, dan: 12025550100 } }),
        JSON.stringify({ ...fixture, unexpected: true }),
      ]) {
        await bucket.put('dispatch-v1.json', invalid);
        const response = await call('dispatch-owner', '*');
        assert.equal(response.status, 503);
        assert.deepEqual(await response.json(), { error: 'dispatch_configuration_unavailable' });
      }
    },
  );
}
