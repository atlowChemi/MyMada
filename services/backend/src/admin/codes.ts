import { authenticatedRoutes, fail, object, text } from '../http.ts';
import { hasGrant, requireGrant } from '../access.ts';
import { columns, publicRequest } from '../requests.ts';
import { credentials } from '../activation.ts';

const ttl = 72 * 60 * 60 * 1000;
const reviewer = `reviewed_by,
  (SELECT name FROM users WHERE firebase_uid=access_requests.reviewed_by) AS reviewer_name`;
const filters = ['all', 'pending', 'approved', 'rejected', 'expired', 'activated'];
const stateSql = `CASE WHEN activated_at IS NOT NULL THEN 'activated'
  WHEN status='approved' AND expires_at<=? THEN 'expired' ELSE status END`;
type Cursor = { filter: string; at: number; revision: number; time: number; id: string };

export const codes = authenticatedRoutes();
codes.use('*', async (c, next) => {
  c.header('Cache-Control', 'no-store');
  await next();
});

codes.get('/', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'codes:view');
  const filter = c.req.query('filter') ?? 'pending';
  if (!filters.includes(filter)) fail(400, 'invalid_filter');
  const after = c.req.query('after');
  let cursor: Cursor | undefined;
  if (after) {
    try {
      if (after.length > 1024) throw new Error();
      cursor = JSON.parse(after) as Cursor;
      if (
        cursor.filter !== filter ||
        !Number.isSafeInteger(cursor.at) ||
        cursor.at > Date.now() ||
        cursor.at < 0 ||
        !Number.isSafeInteger(cursor.revision) ||
        cursor.revision < 0 ||
        !Number.isSafeInteger(cursor.time) ||
        cursor.time < 0 ||
        typeof cursor.id !== 'string' ||
        !cursor.id.length ||
        cursor.id.length > 128
      )
        throw new Error();
    } catch {
      fail(400, 'invalid_cursor');
    }
  }
  if (cursor && cursor.at < Date.now() - 3600000) fail(409, 'stale_cursor');
  const at = cursor?.at ?? Date.now();
  // D1 batch reads share a transaction: revision, grants and rows describe one generation.
  const [meta, page] = await c.env.DB.batch<Record<string, unknown>>([
    c.env.DB.prepare(`SELECT revision, ${hasGrant} AS can_view, ${hasGrant} AS can_approve,
      (SELECT MIN(expires_at) FROM access_requests WHERE status='approved' AND activated_at IS NULL AND expires_at>?) AS next_expiry
      FROM admin_request_generation WHERE id=1`).bind(uid, 'codes:view', uid, 'codes:approve', at),
    c.env.DB.prepare(`SELECT ${columns}, ${stateSql} AS state
      FROM access_requests WHERE (?='all' OR (${stateSql})=?)
      AND (? IS NULL OR COALESCE(created_at,0)<? OR (COALESCE(created_at,0)=? AND id<?))
      AND ${hasGrant} ORDER BY COALESCE(created_at,0) DESC, id DESC LIMIT 51`).bind(
      at,
      filter,
      at,
      filter,
      cursor?.id ?? null,
      cursor?.time ?? 0,
      cursor?.time ?? 0,
      cursor?.id ?? '',
      uid,
      'codes:view',
    ),
  ]);
  const authority = meta!.results[0]!;
  if (!authority.can_view) fail(403, 'forbidden');
  if (cursor && cursor.revision !== authority.revision) fail(409, 'stale_cursor');
  const results = page!.results;
  const last = results[49];
  return c.json({
    requests: results.slice(0, 50),
    canApprove: !!authority.can_approve,
    revision: authority.revision,
    asOf: at,
    nextExpiry: authority.next_expiry,
    next:
      results.length > 50
        ? JSON.stringify({
            filter,
            at,
            revision: authority.revision,
            time: last!.created_at ?? 0,
            id: last!.id,
          })
        : null,
  });
});

codes.get('/:id', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'codes:view');
  const row = await c.env.DB.prepare(
    `SELECT ${columns}, ${reviewer}, legacy_key, ${hasGrant} AS canApprove
     FROM access_requests WHERE id=? AND ${hasGrant}`,
  )
    .bind(uid, 'codes:approve', c.req.param('id'), uid, 'codes:view')
    .first();
  if (!row) {
    await requireGrant(c.env.DB, uid, 'codes:view');
    fail(404, 'not_found');
  }
  return c.json({ ...publicRequest(row), canApprove: !!row.canApprove });
});

codes.post('/:id/review', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'codes:approve');
  const id = c.req.param('id');
  const body = object(await c.req.json(), ['decision', 'reason']);
  if (body.decision !== 'approved' && body.decision !== 'rejected') fail(400, 'invalid_decision');
  const reason = body.reason === undefined ? null : text(body.reason, 2000, { multiline: true });
  const row = await c.env.DB.prepare(
    `SELECT ${columns}, ${reviewer} FROM access_requests WHERE id=?`,
  )
    .bind(id)
    .first();
  if (!row) fail(404, 'not_found');
  if (row.status !== 'pending') {
    if (row.status === body.decision && row.reviewed_by === uid && row.decision_reason === reason)
      return c.json(publicRequest(row));
    fail(409, 'already_reviewed');
  }
  const now = Date.now();
  const issued =
    body.decision === 'approved'
      ? await credentials(c.env, id, String(row.email), now + ttl)
      : null;
  // Conditional UPDATE and dependent INSERTs share one D1 transaction.
  const statements = [
    c.env.DB.prepare(`UPDATE access_requests SET status=?,reviewed_at=?,reviewed_by=?,
    decision_reason=?,issued_at=?,expires_at=? WHERE id=? AND status='pending' AND ${hasGrant} RETURNING id`).bind(
      body.decision,
      now,
      uid,
      reason,
      issued ? now : null,
      issued ? now + ttl : null,
      id,
      uid,
      'codes:approve',
    ),
  ];
  if (issued) {
    statements.push(
      c.env.DB.prepare(`INSERT INTO activation_credentials(request_id,code_verifier,link_verifier)
        SELECT ?,?,? WHERE changes()=1`).bind(id, issued.codeVerifier, issued.linkVerifier),
      c.env.DB.prepare(`INSERT INTO activation_emails(request_id,encrypted_payload,created_at,queued_at)
        SELECT ?,?,?,? WHERE changes()=1`).bind(id, issued.payload, now, now),
    );
  }
  const results = await c.env.DB.batch(statements);
  if (results[0]!.results.length !== 1) {
    await requireGrant(c.env.DB, uid, 'codes:approve');
    const current = await c.env.DB.prepare(
      `SELECT ${columns}, ${reviewer} FROM access_requests WHERE id=?`,
    )
      .bind(id)
      .first();
    if (
      current?.status === body.decision &&
      current.reviewed_by === uid &&
      current.decision_reason === reason
    ) {
      return c.json(publicRequest(current));
    }
    fail(409, 'already_reviewed');
  }
  const updated = await c.env.DB.prepare(
    `SELECT ${columns}, ${reviewer} FROM access_requests WHERE id=?`,
  )
    .bind(id)
    .first();
  return c.json(publicRequest(updated!));
});
