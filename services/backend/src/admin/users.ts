import { authenticatedRoutes, fail } from '../http.ts';
import { hasGrant, requireGrant } from '../access.ts';
import { adminPermissions } from './session.ts';

const filters = ['all', 'users', 'pending', 'accepted', 'expired', 'revoked'];
type Cursor = { filter: string; at: number; key: string };
const status = `CASE WHEN i.revoked_at IS NOT NULL THEN 'revoked'
  WHEN i.accepted_at IS NOT NULL THEN 'accepted' WHEN i.expires_at<=? THEN 'expired' ELSE 'pending' END`;

export const users = authenticatedRoutes();
users.get('/', async (c) => {
  c.header('Cache-Control', 'no-store');
  const actor = c.get('uid');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view');
  const filter = c.req.query('filter') ?? 'all';
  if (!filters.includes(filter)) fail(400, 'invalid_filter');
  const after = c.req.query('after');
  let cursor: Cursor | undefined;
  if (after !== undefined) {
    try {
      if (after.length > 1024) throw new Error();
      cursor = JSON.parse(after) as Cursor;
      if (
        !cursor ||
        cursor.filter !== filter ||
        !Number.isSafeInteger(cursor.at) ||
        cursor.at < 0 ||
        cursor.at > Date.now() ||
        typeof cursor.key !== 'string' ||
        !/^[a-f0-9]{32}:(?:[a-f0-9-]{36})?$/.test(cursor.key)
      )
        throw new Error();
    } catch {
      fail(400, 'invalid_cursor');
    }
  }
  if (cursor && cursor.at < Date.now() - 3600000) fail(409, 'stale_cursor');
  const at = cursor?.at ?? Date.now();
  const [meta, page] = await c.env.DB.batch<Record<string, unknown>>([
    c.env.DB.prepare(`SELECT ${hasGrant} AS can_view,
      (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=?) AS grants,
      (SELECT MIN(expires_at) FROM admin_invitations WHERE accepted_at IS NULL AND revoked_at IS NULL AND expires_at>?) AS next_expiry`).bind(
      actor,
      'admin_permissions:view',
      actor,
      at,
    ),
    // All is one row per user: active admins or a pending user's latest invitation.
    // History filters show invitation records linked to that same internal user.
    // Immutable keys support bounded live pagination, not a cross-request snapshot.
    c.env.DB.prepare(`WITH entries AS (
      SELECT u.id||':'||CASE WHEN ? IN ('all','users') THEN '' ELSE coalesce(i.id,'') END AS key,
        u.id AS user_id, u.state AS user_state,
        CASE WHEN i.id IS NULL THEN 'user' ELSE 'invitation' END AS kind,
        ${status} AS invitation_state,
        CASE WHEN i.id IS NULL THEN
          json_object('id',u.id,'uid',u.firebase_uid,'name',u.name,'email',u.email,'revision',u.permissions_revision,
            'permissions',json((SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=u.firebase_uid)))
        ELSE json_object('id',i.id,'email',i.email,'inviter_uid',i.inviter_uid,'permissions',json(i.permissions),
          'expires_at',i.expires_at,'sent_at',e.sent_at,'last_error',e.last_error,'resend_count',e.resend_count) END AS payload
      FROM users u LEFT JOIN admin_invitations i ON i.user_id=u.id AND
        (? NOT IN ('all','users') OR (u.state='pending' AND ?='all' AND
          i.id=(SELECT id FROM admin_invitations WHERE user_id=u.id ORDER BY created_at DESC,id DESC LIMIT 1)))
      LEFT JOIN invitation_emails e ON e.request_id=i.id
      WHERE ((?='all' AND u.state='pending' AND i.id IS NOT NULL)
        OR (? IN ('all','users') AND u.state='active' AND EXISTS (
          SELECT 1 FROM user_permissions WHERE user_uid=u.firebase_uid AND permission IN (${adminPermissions.map(() => '?').join(',')})))
        OR (? NOT IN ('all','users') AND i.id IS NOT NULL AND (${status})=?)))
      SELECT * FROM entries WHERE key>? AND ${hasGrant} ORDER BY key LIMIT 51`).bind(
      filter,
      at,
      filter,
      filter,
      filter,
      filter,
      ...adminPermissions,
      filter,
      at,
      filter,
      cursor?.key ?? '',
      actor,
      'admin_permissions:view',
    ),
  ]);
  const authority = meta!.results[0]!;
  if (!authority.can_view) fail(403, 'forbidden');
  const rows = page!.results;
  return c.json({
    entries: rows.slice(0, 50).map((r) => ({
      key: r.key,
      user_id: r.user_id,
      user_state: r.user_state,
      kind: r.kind,
      ...(r.kind === 'user'
        ? { user: JSON.parse(r.payload as string) }
        : { invitation: { ...JSON.parse(r.payload as string), status: r.invitation_state } }),
    })),
    actor_uid: actor,
    actor_permissions: JSON.parse(authority.grants as string),
    asOf: at,
    nextExpiry: authority.next_expiry,
    next: rows.length > 50 ? JSON.stringify({ filter, at, key: rows[49]!.key }) : null,
  });
});
