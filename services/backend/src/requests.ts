import { authenticatedRoutes, fail, object, text, uuid } from './http.ts';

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
    const row = await db
      .prepare(`SELECT ${columns}, installation_uid FROM access_requests WHERE id=?`)
      .bind(id)
      .first();
    if (!row) return null;
    if (
      row.installation_uid !== uid ||
      row.name !== name ||
      row.email !== email ||
      row.reason !== reason
    ) {
      fail(409, 'request_id_conflict');
    }
    delete row.installation_uid;
    return publicRequest(row);
  };
  const previous = await existing();
  if (previous) return { body: previous, status: 200 as const };
  try {
    await db
      .prepare(`INSERT INTO access_requests
      (id,installation_uid,name,email,reason,status,created_at) VALUES (?,?,?,?,?,'pending',?)`)
      .bind(id, uid, name, email, reason, Date.now())
      .run();
  } catch (error) {
    const retry = await existing();
    if (retry) return { body: retry, status: 200 as const };
    if (String(error).includes('active_request_exists')) {
      const row = await db
        .prepare(`SELECT ${columns} FROM access_requests
        WHERE installation_uid=? AND (status='pending' OR (status='approved' AND
          (activated_at IS NOT NULL OR expires_at > ?))) LIMIT 1`)
        .bind(uid, Date.now())
        .first();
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
  const { results } = await c.env.DB.prepare(`SELECT ${columns} FROM access_requests
    WHERE installation_uid=? AND id>? ORDER BY id LIMIT 51`)
    .bind(c.get('uid'), cursor)
    .all();
  return c.json({
    requests: results.slice(0, 50).map(publicRequest),
    next: results.length > 50 ? results[49]!.id : null,
  });
});

requests.get('/:id', async (c) => {
  const row = await c.env.DB.prepare(
    `SELECT ${columns} FROM access_requests WHERE id=? AND installation_uid=?`,
  )
    .bind(c.req.param('id'), c.get('uid'))
    .first();
  if (!row) fail(404, 'not_found');
  return c.json(publicRequest(row));
});
