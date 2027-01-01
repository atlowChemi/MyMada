import {
  closedIncidents,
  closeIncident,
  closure,
  incidentDetail,
  latestOccurrence,
  openIncidents,
  outstanding,
  reportHealth,
  reportPage,
} from '@mymada/db/alerts';
import { batch } from 'reylo';
import { requireGrant } from '../access.ts';
import { authenticatedRoutes, fail, object, uuid } from '../http.ts';

const period = 48 * 60 * 60_000;
const first = Number.MAX_SAFE_INTEGER;
export const alerts = authenticatedRoutes({ provisionUser: false });
alerts.use('*', async (c, next) => {
  if (c.req.method === 'POST')
    await requireGrant(c.env.DB, c.get('uid'), 'alert:view', 'alert:resolve');
  else await requireGrant(c.env.DB, c.get('uid'), 'alert:view');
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
  const [incident, latest, receipt] = await batch(c.env.DB, [
    incidentDetail.bindParams({ id }),
    latestOccurrence.bindParams({ id }),
    closure.bindParams({ id }),
  ]);
  if (!incident) fail(404, 'incident_unavailable');
  return c.json({
    incident,
    latest,
    closure: receipt && {
      action: receipt.action,
      reason: receipt.reason,
      closed_at: receipt.closed_at,
      version: receipt.version,
      by_me: receipt.actor_uid === c.get('uid'),
    },
  });
});

alerts.post('/incidents/:id/close', async (c) => {
  const id = c.req.param('id');
  const actor = c.get('uid');
  const { command_id, version, action, reason, confirmed } = object(await c.req.json(), [
    'command_id',
    'version',
    'action',
    'reason',
    'confirmed',
  ]);
  if (
    !uuid.test(id) ||
    typeof command_id !== 'string' ||
    !uuid.test(command_id) ||
    typeof version !== 'number' ||
    !Number.isSafeInteger(version) ||
    version < 1 ||
    confirmed !== true ||
    !(
      (action === 'resolve' && (reason === 'recovered' || reason === 'handled_manually')) ||
      (action === 'dismiss' && (reason === 'duplicate' || reason === 'no_action_needed'))
    )
  )
    fail(400, 'invalid_closure');
  const [, receipt] = await batch(c.env.DB, [
    closeIncident.bindParams({
      id,
      actor,
      command: command_id,
      version,
      action,
      reason,
      now: Date.now(),
    }),
    closure.bindParams({ id }),
  ]);
  if (
    !receipt ||
    receipt.actor_uid !== actor ||
    receipt.command_id !== command_id ||
    receipt.version !== version ||
    receipt.action !== action ||
    receipt.reason !== reason
  )
    fail(409, 'incident_changed');
  return c.json({
    id,
    command_id,
    version,
    state: action === 'resolve' ? 'resolved' : 'dismissed',
    closed_at: receipt.closed_at,
  });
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
