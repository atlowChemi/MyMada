import { authenticatedRoutes } from '../http.ts';
import type { Permission } from '../access.ts';
import sessionGrants from '../queries/admin-users/session.sql';
import setInitialName from '../queries/admin-users/set-initial-name.sql';

export const session = authenticatedRoutes();
export const adminPermissions = [
  'codes:view',
  'codes:approve',
  'dictionary:view',
  'dictionary:approve',
  'vitals:write',
  'admin_permissions:view',
  'admin_permissions:add',
  'admin_permissions:delete',
  'admin_permissions:invite',
  'chat:view_all',
  'chat:reply',
  'chat:delete',
] satisfies Permission[];
export const admins = JSON.stringify(adminPermissions);
session.get('/', async (c) => {
  const uid = c.get('uid');
  const results = await sessionGrants.run(c.env.DB, { uid, admins });
  const grants = results.map((row) => row.permission);
  c.header('Cache-Control', 'no-store');
  if (!grants.length) return c.json({ error: 'forbidden' }, 403);
  const name = c.get('displayName');
  if (name) await setInitialName.run(c.env.DB, { uid, admins, name });
  return c.json({ uid, grants });
});
