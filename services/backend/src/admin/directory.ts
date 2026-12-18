import { authenticatedRoutes, fail } from '../http.ts';
import { hasGrant, requireGrant } from '../access.ts';
import { adminPermissions } from './session.ts';

const filters = ['all', 'users', 'pending', 'accepted', 'expired', 'revoked'];
type Cursor = { filter: string; at: number; revision: number; sort: string; key: string };

export const directory = authenticatedRoutes();
directory.get('/', async (c) => {
  c.header('Cache-Control', 'no-store');
  const actor = c.get('uid');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view');
  const filter = c.req.query('filter') ?? 'all';
  if (!filters.includes(filter)) fail(400, 'invalid_filter');
  const after = c.req.query('after');
  let cursor: Cursor | undefined;
  if (after !== undefined) {
    try {
      if (after.length > 4096) throw new Error();
      cursor = JSON.parse(after) as Cursor;
      if (
        !cursor ||
        cursor.filter !== filter ||
        !Number.isSafeInteger(cursor.at) ||
        cursor.at < 0 ||
        cursor.at > Date.now() ||
        !Number.isSafeInteger(cursor.revision) ||
        cursor.revision < 0 ||
        typeof cursor.sort !== 'string' ||
        cursor.sort.length > 254 ||
        typeof cursor.key !== 'string' ||
        !/^(user|invitation):.{1,128}$/.test(cursor.key)
      )
        throw new Error();
    } catch {
      fail(400, 'invalid_cursor');
    }
  }
  if (cursor && cursor.at < Date.now() - 3600000) fail(409, 'stale_cursor');
  const at = cursor?.at ?? Date.now();
  // One transaction and generation across both kinds; never merge independent client pages.
  const [meta, page] = await c.env.DB.batch<Record<string, unknown>>([
    c.env.DB.prepare(`SELECT revision, ${hasGrant} AS can_view,
      (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=?) AS grants,
      (SELECT MIN(expires_at) FROM admin_invitations WHERE accepted_at IS NULL AND revoked_at IS NULL AND expires_at>?) AS next_expiry
      FROM admin_directory_generation WHERE id=1`).bind(actor, 'admin_permissions:view', actor, at),
    c.env.DB.prepare(`WITH entries AS (
      SELECT 'user:'||firebase_uid AS key, lower(COALESCE(name,email,firebase_uid)) AS sort,
        'users' AS state, 'user' AS kind,
        json_object('uid',firebase_uid,'name',name,'email',email,'revision',permissions_revision,
          'permissions',json((SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=users.firebase_uid))) AS payload
      FROM users WHERE EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=users.firebase_uid
        AND permission IN (${adminPermissions.map(() => '?').join(',')}))
      UNION ALL
      SELECT 'invitation:'||i.id,lower(i.email),
        CASE WHEN i.revoked_at IS NOT NULL THEN 'revoked' WHEN i.accepted_at IS NOT NULL THEN 'accepted'
          WHEN i.expires_at<=? THEN 'expired' ELSE 'pending' END,
        'invitation',
        json_object('id',i.id,'email',i.email,'inviter_uid',i.inviter_uid,'permissions',json(i.permissions),
          'expires_at',i.expires_at,'sent_at',e.sent_at,'last_error',e.last_error,'resend_count',e.resend_count)
      FROM admin_invitations i JOIN invitation_emails e ON e.request_id=i.id)
      SELECT key,sort,state,kind,payload FROM entries
      WHERE (?='all' OR state=?) AND (? IS NULL OR sort>? OR (sort=? AND key>?))
        AND ${hasGrant} ORDER BY sort,key LIMIT 51`).bind(
      ...adminPermissions,
      at,
      filter,
      filter,
      cursor?.key ?? null,
      cursor?.sort ?? '',
      cursor?.sort ?? '',
      cursor?.key ?? '',
      actor,
      'admin_permissions:view',
    ),
  ]);
  const authority = meta!.results[0]!;
  if (!authority.can_view) fail(403, 'forbidden');
  if (cursor && cursor.revision !== authority.revision) fail(409, 'stale_cursor');
  const rows = page!.results;
  const last = rows[49];
  return c.json({
    entries: rows.slice(0, 50).map((r) => ({
      kind: r.kind,
      ...(r.kind === 'user'
        ? { user: JSON.parse(r.payload as string) }
        : { invitation: { ...JSON.parse(r.payload as string), status: r.state } }),
    })),
    actor_uid: actor,
    actor_permissions: JSON.parse(authority.grants as string),
    asOf: at,
    nextExpiry: authority.next_expiry,
    next:
      rows.length > 50
        ? JSON.stringify({
            filter,
            at,
            revision: authority.revision,
            sort: last!.sort,
            key: last!.key,
          })
        : null,
  });
});
