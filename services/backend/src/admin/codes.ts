import { authenticatedRoutes, fail, object, text } from '../http.ts';
import { hasGrant, requireGrant } from '../access.ts';
import { columns, publicRequest } from '../requests.ts';
import { credentials } from '../activation.ts';

const ttl = 72 * 60 * 60 * 1000;

export const codes = authenticatedRoutes();

codes.get('/', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'codes:view');
  const cursor = c.req.query('after') ?? '';
  if (cursor.length > 128) fail(400, 'invalid_cursor');
  const { results } =
    await c.env.DB.prepare(`SELECT ${columns}, installation_uid, reviewed_by, legacy_key
    FROM access_requests WHERE id>? AND ${hasGrant} ORDER BY id LIMIT 51`)
      .bind(cursor, uid, 'codes:view')
      .all();
  return c.json({
    requests: results.slice(0, 50).map(publicRequest),
    next: results.length > 50 ? results[49]!.id : null,
  });
});

codes.post('/:id/review', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'codes:approve');
  const id = c.req.param('id');
  const body = object(await c.req.json(), ['decision', 'reason']);
  if (body.decision !== 'approved' && body.decision !== 'rejected') fail(400, 'invalid_decision');
  const reason = body.reason === undefined ? null : text(body.reason, 2000, { multiline: true });
  const row = await c.env.DB.prepare(
    `SELECT ${columns}, reviewed_by FROM access_requests WHERE id=?`,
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
      `SELECT ${columns}, reviewed_by FROM access_requests WHERE id=?`,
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
    `SELECT ${columns}, reviewed_by FROM access_requests WHERE id=?`,
  )
    .bind(id)
    .first();
  return c.json(publicRequest(updated!));
});
