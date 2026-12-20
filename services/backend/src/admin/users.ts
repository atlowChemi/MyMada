import { batch } from 'reylo';
import { authenticatedRoutes, fail } from '../http.ts';
import { requireGrant } from '../access.ts';
import { admins } from './session.ts';
import listAuthority from '../queries/admin-users/list-authority.sql';
import listEntries from '../queries/admin-users/list-entries.sql';

const filters = ['all', 'users', 'pending', 'accepted', 'expired', 'revoked'];
type Cursor = { filter: string; at: number; key: string };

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
  const [authority, rows] = await batch(c.env.DB, [
    listAuthority.bindParams({ actor, at }),
    listEntries.bindParams({ actor, at, filter, admins, after: cursor?.key ?? '' }),
  ]);
  if (!authority.can_view) fail(403, 'forbidden');
  return c.json({
    entries: rows.slice(0, 50).map((r) => ({
      key: r.key,
      user_id: r.user_id,
      user_state: r.user_state,
      kind: r.kind,
      ...(r.kind === 'user'
        ? { user: JSON.parse(r.payload) }
        : { invitation: { ...JSON.parse(r.payload), status: r.invitation_state } }),
    })),
    actor_uid: actor,
    actor_permissions: authority.grants,
    asOf: at,
    nextExpiry: authority.next_expiry,
    next: rows.length > 50 ? JSON.stringify({ filter, at, key: rows[49]!.key }) : null,
  });
});
