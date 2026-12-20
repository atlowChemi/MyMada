import { Hono } from 'hono';
import { requireGrant } from './access.ts';
import { authenticatedRoutes, fail, object, type ApiEnv } from './http.ts';
import current from './queries/vitals/current.sql';
import publish from './queries/vitals/publish.sql';

const ages = ['adult', 'child', 'baby'];
const metrics = ['pulse', 'breathing', 'systolic', 'diastolic'];

// Preserve the deployed Vitals rules and Android Int range.
function bound(value: unknown) {
  if (typeof value !== 'number' || !Number.isInteger(value) || value < 0 || value > 2147483647)
    fail(400, 'invalid_vitals');
  return value;
}

function validateRanges(value: unknown) {
  const ranges = object(value, ages);
  for (const age of ages) {
    const group = object(ranges[age], metrics);
    for (const metric of metrics) {
      const pair = object(group[metric], ['low', 'high']);
      if (bound(pair.low) > bound(pair.high)) fail(400, 'invalid_vitals');
    }
  }
  return ranges;
}

export const vitals = new Hono<ApiEnv>();
vitals.get('/', async (c) => {
  const row = await current.run(c.env.DB);
  if (!row) fail(503, 'vitals_unavailable');
  let ranges;
  try {
    ranges = validateRanges(JSON.parse(row.ranges));
  } catch {
    fail(503, 'vitals_unavailable');
  }
  const tag = `"vitals-${row.revision}"`;
  c.header('Cache-Control', 'public, no-cache');
  c.header('ETag', tag);
  const matches = c.req
    .header('If-None-Match')
    ?.split(',')
    .some((value) => value.trim() === '*' || value.trim().replace(/^W\//, '') === tag);
  if (matches) return c.body(null, 304);
  return c.json({ revision: row.revision, ranges });
});

export const adminVitals = authenticatedRoutes({ provisionUser: false });
adminVitals.put('/', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'vitals:write');
  const { revision, ranges } = object(await c.req.json(), ['revision', 'ranges']);
  if (typeof revision !== 'number' || !Number.isSafeInteger(revision) || revision < 1)
    fail(400, 'invalid_revision');
  const saved = await publish.run(c.env.DB, {
    uid,
    revision,
    ranges: JSON.stringify(validateRanges(ranges)),
    now: Date.now(),
  });
  if (!saved) fail(409, 'vitals_changed_retry');
  return c.json(saved);
});
