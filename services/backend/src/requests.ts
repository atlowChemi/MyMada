import { authenticatedRoutes, fail, object, text, uuid } from './http.ts';
import getById from './queries/requests/get-by-id.sql';
import getOwned from './queries/requests/get-owned.sql';
import getActive from './queries/requests/get-active.sql';
import listOwned from './queries/requests/list-owned.sql';
import submit from './queries/requests/submit.sql';

export const columns =
  'id, name, email, reason, status, created_at, reviewed_at, decision_reason, expires_at, activated_at';

export function publicRequest(row: Record<string, unknown>) {
  return {
    ...row,
    state:
      row.activated_at !== null
        ? 'activated'
        : row.status === 'approved' && Number(row.expires_at) <= Date.now()
          ? 'expired'
          : row.status,
  };
}

export const requests = authenticatedRoutes();

export async function submitRequest(db: D1Database, uid: string, input: unknown) {
  const body = object(input, ['id', 'name', 'email', 'reason']);
  const id = text(body.id, 36).toLowerCase();
  if (!uuid.test(id)) fail(400, 'invalid_request_id');
  const name = text(body.name, 200);
  const email = text(body.email, 254);
  const reason = text(body.reason, 2000, { multiline: true });
  if (!/^[^\s@<>,;:"\\]+@[^\s@<>,;:"\\]+\.[^\s@<>,;:"\\]+$/.test(email)) fail(400, 'invalid_email');
  const existing = async () => {
    const row = await getById.run(db, { id });
    if (!row) return null;
    const { installation_uid, ...request } = row;
    if (
      installation_uid !== uid ||
      row.name !== name ||
      row.email !== email ||
      row.reason !== reason
    ) {
      fail(409, 'request_id_conflict');
    }
    return publicRequest(request);
  };
  const previous = await existing();
  if (previous) return { body: previous, status: 200 as const };
  try {
    await submit.run(db, { id, uid, name, email, reason, now: Date.now() });
  } catch (error) {
    const retry = await existing();
    if (retry) return { body: retry, status: 200 as const };
    if (String(error).includes('active_request_exists')) {
      const row = await getActive.run(db, { uid, now: Date.now() });
      return {
        body: { error: 'active_request_exists', request: row ? publicRequest(row) : null },
        status: 409 as const,
      };
    }
    throw error;
  }
  return { body: await existing(), status: 201 as const };
}

requests.post('/', async (c) => {
  const result = await submitRequest(c.env.DB, c.get('uid'), await c.req.json());
  return c.json(result.body, result.status);
});

requests.get('/', async (c) => {
  const cursor = c.req.query('after') ?? '';
  if (cursor && !uuid.test(cursor)) fail(400, 'invalid_cursor');
  const results = await listOwned.run(c.env.DB, { uid: c.get('uid'), after: cursor });
  return c.json({
    requests: results.slice(0, 50).map(publicRequest),
    next: results.length > 50 ? results[49]!.id : null,
  });
});

requests.get('/:id', async (c) => {
  const row = await getOwned.run(c.env.DB, { id: c.req.param('id'), uid: c.get('uid') });
  if (!row) fail(404, 'not_found');
  return c.json(publicRequest(row));
});
