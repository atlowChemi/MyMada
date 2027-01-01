import {
  closedIncidents,
  incidentDetail,
  latestOccurrence,
  openIncidents,
  outstanding,
  reportHealth,
  reportPage,
} from '@mymada/db/alerts';
import { batch } from 'reylo';
import { requireGrant } from '../access.ts';
import { authenticatedRoutes, fail, uuid } from '../http.ts';

const period = 48 * 60 * 60_000;
const first = Number.MAX_SAFE_INTEGER;
export const alerts = authenticatedRoutes({ provisionUser: false });
alerts.use('*', async (c, next) => {
  await requireGrant(c.env.DB, c.get('uid'), 'alert:view');
  await next();
});

alerts.get('/incidents', async (c) => {
  const filter = c.req.query('filter') ?? 'open';
  if (filter !== 'open' && filter !== 'closed') fail(400, 'invalid_filter');
  const after = c.req.query('after');
  let before = first,
    id = '';
  if (after !== undefined) {
    const parts = after.split(':');
    if (
      parts.length !== 3 ||
      parts[0] !== filter ||
      !/^\d{1,16}$/.test(parts[1]!) ||
      !Number.isSafeInteger(Number(parts[1])) ||
      !uuid.test(parts[2]!)
    )
      fail(400, 'invalid_cursor');
    before = Number(parts[1]);
    id = parts[2]!;
  }
  const rows = await (filter === 'open' ? openIncidents : closedIncidents).run(c.env.DB, {
    before,
    id,
  });
  const last = rows[24];
  return c.json({
    incidents: rows.slice(0, 25),
    next:
      rows.length > 25 && last ? `${filter}:${last.resolved_at ?? last.last_at}:${last.id}` : null,
  });
});

alerts.get('/incidents/:id', async (c) => {
  const id = c.req.param('id');
  if (!uuid.test(id)) fail(400, 'invalid_id');
  const [incident, latest] = await batch(c.env.DB, [
    incidentDetail.bindParams({ id }),
    latestOccurrence.bindParams({ id }),
  ]);
  if (!incident) fail(404, 'incident_unavailable');
  return c.json({ incident, latest });
});

alerts.get('/reports', async (c) => {
  const after = c.req.query('after');
  const before = after === undefined ? first : Number(after);
  if (
    after !== undefined &&
    (!/^\d{1,16}$/.test(after) || !Number.isSafeInteger(before) || before % period !== 0)
  )
    fail(400, 'invalid_cursor');
  const rows = await reportPage.run(c.env.DB, { before, size: 26 });
  return c.json({
    reports: rows.slice(0, 25),
    next: rows.length > 25 ? String(rows[24]!.end_at) : null,
  });
});

alerts.get('/status', async (c) => {
  const now = Date.now();
  const expected = now - (now % period);
  const [open, health, reports] = await batch(c.env.DB, [
    outstanding.bindParams({}),
    reportHealth.bindParams({}),
    reportPage.bindParams({ before: expected + 1, size: 1 }),
  ]);
  const latest = reports[0] ?? null;
  return c.json({
    outstanding: open.total,
    latest,
    next_expected_at: expected + period,
    report_missing: latest?.end_at !== expected,
    channels: health.map(({ channel, accepted_at, report_at, failed_at, failure, outage_id }) => ({
      channel,
      accepted_at,
      report_at,
      failed_at,
      failure,
      outage: outage_id !== null,
    })),
  });
});
