import { session as sessionGrants, setInitialName } from '@mymada/db/admin-users';
import { authenticatedRoutes } from '../http.ts';
import type { Permission } from '../access.ts';

export const session = authenticatedRoutes();
export const adminPermissions = [
  'alert:view',
  'alert:resolve',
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
const admins = JSON.stringify(adminPermissions);
session.get('/', async (c) => {
  const uid = c.get('uid');
  const row = await sessionGrants.run(c.env.DB, { uid });
  const permissions: Permission[] = JSON.parse(row?.directory_permissions ?? '[]');
  const grants = permissions.filter((p) => adminPermissions.some((grant) => grant === p));
  c.header('Cache-Control', 'no-store');
  if (!grants.length || (grants.includes('alert:resolve') && !grants.includes('alert:view')))
    return c.json({ error: 'forbidden' }, 403);
  const name = c.get('displayName');
  if (name) await setInitialName.run(c.env.DB, { uid, admins, name });
  return c.json({ uid, grants });
});
