import { authenticatedRoutes } from '../http.ts';
import type { Permission } from '../access.ts';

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
session.get('/', async (c) => {
  const { results } = await c.env.DB.prepare(
    `SELECT permission FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
       WHERE user_uid=? AND permission IN (${adminPermissions.map(() => '?').join(',')}) ORDER BY permission`,
  )
    .bind(c.get('uid'), ...adminPermissions)
    .all<{ permission: string }>();
  const grants = results.map((row) => row.permission);
  c.header('Cache-Control', 'no-store');
  if (!grants.length) return c.json({ error: 'forbidden' }, 403);
  if (c.get('displayName'))
    await c.env.DB.prepare(
      `UPDATE users SET name=? WHERE firebase_uid=? AND name IS NULL
     AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=users.firebase_uid
       AND permission IN (${adminPermissions.map(() => '?').join(',')}))`,
    )
      .bind(c.get('displayName'), c.get('uid'), ...adminPermissions)
      .run();
  return c.json({ uid: c.get('uid'), grants });
});
