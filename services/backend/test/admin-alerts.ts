import assert from 'node:assert/strict';
import type { Miniflare } from 'miniflare';

export async function testAdminAlerts(mf: Miniflare, token: (uid: string) => Promise<string>) {
  const db = await mf.getD1Database('DB');
  const bearer = await token('investigator');
  const get = async (path: string, auth: string | null = bearer) => {
    const response = await mf.dispatchFetch(`https://backend/api/admin/alerts/${path}`, {
      headers: auth ? { authorization: `Bearer ${auth}` } : {},
    });
    assert.equal(response.headers.get('cache-control'), 'no-store');
    return response;
  };
  const read = async (path: string) => {
    const response = await get(path);
    assert.equal(response.status, 200);
    const text = await response.text();
    assert.doesNotMatch(
      text,
      /private|target_key|job_id|installation_id|delivery_key|outage_id|body/,
    );
    return JSON.parse(text);
  };
  assert.equal((await get('status', null)).status, 401);
  await db.prepare("INSERT INTO users(firebase_uid) VALUES('investigator')").run();
  assert.equal((await get('incidents/invalid')).status, 403);
  await db.prepare("INSERT INTO user_permissions VALUES('investigator','alert:view')").run();
  assert.equal((await read('status')).report_missing, true);
  assert.equal((await get('incidents/invalid')).status, 400);
  assert.equal((await get(`incidents/${crypto.randomUUID()}`)).status, 404);
  const ids = Array.from({ length: 52 }, () => crypto.randomUUID());
  const period = 172800000;
  const end = Math.floor(Date.now() / period) * period;
  await db.batch([
    ...ids.map((id, i) =>
      db
        .prepare(`INSERT INTO alert_incidents
      (id,environment,target_key,channel,event,job_id,first_at,last_at,state,resolved_at)
      VALUES(?,'development',?,'email','activation',?,1,2,?,?)`)
        .bind(
          id,
          id.padEnd(64, 'x'),
          crypto.randomUUID(),
          i < 26 ? 'open' : i === 26 ? 'dismissed' : 'resolved',
          i < 26 ? null : 3,
        ),
    ),
    db
      .prepare(
        `INSERT INTO alert_occurrences VALUES(?,?,'dlq','unknown',1,4),(?,?,'provider','configuration',2,6)`,
      )
      .bind('x'.repeat(64), ids[0], 'y'.repeat(64), ids[0]),
    ...ids
      .slice(0, 26)
      .map((id, i) =>
        db
          .prepare("INSERT INTO alert_reports VALUES(?,?,'critical','private')")
          .bind(end - i * period, id),
      ),
    db.prepare(
      "INSERT INTO alert_channel_health(channel,accepted_at,failed_at,failure,outage_id) VALUES('email',1,2,'temporary','private')",
    ),
  ]);
  for (const filter of ['open', 'closed']) {
    const path = `incidents?filter=${filter}`;
    const page = await read(path);
    assert.equal(page.incidents.length, 25);
    const next = await read(`${path}&after=${page.next}`);
    assert.equal(next.next, null);
    assert.deepEqual(
      [...page.incidents, ...next.incidents].map((row) => row.id),
      (filter === 'open' ? ids.slice(0, 26) : ids.slice(26)).sort().reverse(),
    );
    assert.equal(
      (await get(`incidents?filter=${filter === 'open' ? 'closed' : 'open'}&after=${page.next}`))
        .status,
      400,
    );
  }
  const detail = await read(`incidents/${ids[0]}`);
  assert.deepEqual(detail.latest, {
    source: 'provider',
    reason: 'configuration',
    occurred_at: 2,
    attempts: 6,
  });
  const status = await read('status');
  assert.equal(status.outstanding, 26);
  assert.equal(status.report_missing, false);
  assert.equal(status.next_expected_at, end + period);
  assert.equal(status.latest.id, ids[0]);
  assert.equal(status.channels[0].outage, true);
  const reports = await read('reports');
  assert.equal(reports.reports.length, 25);
  assert.deepEqual(await read(`reports?after=${reports.next}`), {
    reports: [{ id: ids[25], severity: 'critical', end_at: end - 25 * period }],
    next: null,
  });
  assert.equal((await get('reports?after=1')).status, 400);
  await db
    .prepare(
      "DELETE FROM user_permissions WHERE user_uid='investigator' AND permission='alert:view'",
    )
    .run();
  for (const path of [
    'status',
    'reports',
    'incidents',
    `incidents/${ids[0]}`,
    `incidents/${crypto.randomUUID()}`,
  ])
    assert.equal((await get(path)).status, 403);
}
