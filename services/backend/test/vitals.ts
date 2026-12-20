import assert from 'node:assert/strict';
import type { Miniflare } from 'miniflare';

export async function testVitals(mf: Miniflare, token: (uid: string) => Promise<string>) {
  const db = await mf.getD1Database('DB');
  const read = (tag?: string) =>
    mf.dispatchFetch('https://backend/api/vitals', {
      headers: tag ? { 'If-None-Match': tag } : {},
    });
  const user = 'vitals-editor';
  const authorization = `Bearer ${await token(user)}`;
  const write = (body: unknown, auth = authorization) =>
    mf.dispatchFetch('https://backend/api/admin/vitals', {
      method: 'PUT',
      headers: { authorization: auth, 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
  const initial = await read();
  assert.equal(initial.status, 200);
  const tag = initial.headers.get('etag');
  assert.ok(tag);
  const snapshot = (await initial.json()) as {
    revision: number;
    ranges: Record<string, Record<string, { low: number; high: number }>>;
  };
  assert.deepEqual(Object.keys(snapshot).sort(), ['ranges', 'revision']);
  assert.equal(snapshot.revision, 1);
  const { adult, child, baby } = snapshot.ranges;
  assert.deepEqual(
    [adult.pulse, child.breathing, baby.diastolic],
    [
      { low: 60, high: 100 },
      { low: 18, high: 30 },
      { low: 40, high: 60 },
    ],
  );
  assert.equal((await read(`"other", W/${tag}`)).status, 304);
  assert.equal((await write(snapshot, '')).status, 401);
  await db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').bind(user).run();
  assert.equal((await write(snapshot)).status, 403);
  await db.prepare("INSERT INTO user_permissions VALUES (?, 'vitals:write')").bind(user).run();
  const session = await mf.dispatchFetch('https://backend/api/admin/session', {
    headers: { authorization },
  });
  assert.deepEqual(await session.json(), { uid: user, grants: ['vitals:write'] });

  for (const invalid of [
    { ...snapshot, published_by: user },
    { ...snapshot, revision: '1' },
    { ...snapshot, ranges: { adult, child } },
    { ...snapshot, ranges: { ...snapshot.ranges, child: {} } },
    ...[
      null,
      [],
      { low: 1 },
      { low: 90, high: 89 },
      { low: 1, high: 2, extra: 0 },
      ...[-1, 1.5, '1', false, 2147483648].map((high) => ({ low: 0, high })),
    ].map((pulse) => ({ ...snapshot, ranges: { ...snapshot.ranges, baby: { ...baby, pulse } } })),
  ])
    assert.equal((await write(invalid)).status, 400);
  assert.deepEqual(await (await read()).json(), snapshot);

  const edits = [61, 62].map((low) => ({
    ...snapshot,
    ranges: { ...snapshot.ranges, adult: { ...adult, pulse: { low, high: 100 } } },
  }));
  const replies = await Promise.all(edits.map((edit) => write(edit)));
  assert.deepEqual(
    replies.map((r) => r.status).sort((a, b) => a - b),
    [200, 409],
  );
  const winner = replies.findIndex((r) => r.status === 200);
  assert.deepEqual(await replies[winner].json(), { revision: 2 });
  const next = await read(tag);
  assert.equal(next.status, 200);
  assert.notEqual(next.headers.get('etag'), tag);
  const published = { ...edits[winner], revision: 2 };
  assert.deepEqual(await next.json(), published);
  assert.equal(
    await db
      .prepare('SELECT published_by FROM vitals_revisions WHERE revision=2')
      .first('published_by'),
    user,
  );
  await db
    .prepare("DELETE FROM user_permissions WHERE user_uid=? AND permission='vitals:write'")
    .bind(user)
    .run();
  assert.equal((await write(published)).status, 403);
  await assert.rejects(
    db.prepare('DELETE FROM vitals_revisions WHERE revision=1').run(),
    /immutable_vitals_revision/,
  );
}
