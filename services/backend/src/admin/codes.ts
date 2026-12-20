import { authenticatedRoutes, fail, object, text } from '../http.ts';
import { batch } from 'reylo';
import { requireGrant } from '../access.ts';
import { publicRequest } from '../requests.ts';
import { credentials } from '../activation.ts';
import listAuthority from '../queries/admin-codes/list-authority.sql';
import listRequests from '../queries/admin-codes/list-requests.sql';
import detail from '../queries/admin-codes/detail.sql';
import reviewState from '../queries/admin-codes/review-state.sql';
import review from '../queries/admin-codes/review.sql';
import issue from '../queries/activation/issue.sql';
import queueEmail from '../queries/activation/queue-email.sql';

const ttl = 72 * 60 * 60 * 1000;
const filters = ['all', 'pending', 'approved', 'rejected', 'expired', 'activated'];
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
  const [authority, results] = await batch(c.env.DB, [
    listAuthority.bindParams({ uid, at }),
    listRequests.bindParams({
      uid,
      at,
      filter,
      after: cursor?.id ?? null,
      time: cursor?.time ?? 0,
    }),
  ]);
  if (!authority?.can_view) fail(403, 'forbidden');
  if (cursor && cursor.revision !== authority.revision) fail(409, 'stale_cursor');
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
  const row = await detail.run(c.env.DB, { uid, id: c.req.param('id') });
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
  const row = await reviewState.run(c.env.DB, { id });
  if (!row) fail(404, 'not_found');
  if (row.status !== 'pending') {
    if (row.status === body.decision && row.reviewed_by === uid && row.decision_reason === reason)
      return c.json(publicRequest(row));
    fail(409, 'already_reviewed');
  }
  const now = Date.now();
  const issued =
    body.decision === 'approved' ? await credentials(c.env, id, row.email, now + ttl) : null;
  // Conditional UPDATE and dependent INSERTs share one D1 transaction.
  const [changed] = await batch(c.env.DB, [
    review.bindParams({
      id,
      uid,
      decision: body.decision,
      now,
      reason,
      issued: issued ? now : null,
      expires: issued ? now + ttl : null,
    }),
    ...(issued
      ? [
          issue.bindParams({
            id,
            codeVerifier: issued.codeVerifier,
            linkVerifier: issued.linkVerifier,
          }),
          queueEmail.bindParams({ id, payload: issued.payload, now }),
        ]
      : []),
  ]);
  if (!changed) {
    await requireGrant(c.env.DB, uid, 'codes:approve');
    const current = await reviewState.run(c.env.DB, { id });
    if (
      current?.status === body.decision &&
      current.reviewed_by === uid &&
      current.decision_reason === reason
    ) {
      return c.json(publicRequest(current));
    }
    fail(409, 'already_reviewed');
  }
  const updated = await reviewState.run(c.env.DB, { id });
  return c.json(publicRequest(updated!));
});
