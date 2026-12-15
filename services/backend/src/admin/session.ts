import { authenticatedRoutes } from '../http.ts';
import { permissions } from '../access.ts';

export const session = authenticatedRoutes();
const adminPermissions = permissions.filter((permission) => permission !== 'dispatch:read');
session.get('/', async (c) => {
  const { results } = await c.env.DB.prepare(
    `SELECT permission FROM user_permissions WHERE user_uid=? AND permission IN (${adminPermissions.map(() => '?').join(',')}) ORDER BY permission`,
  )
    .bind(c.get('uid'), ...adminPermissions)
    .all<{ permission: string }>();
  const grants = results.map((row) => row.permission);
  c.header('Cache-Control', 'no-store');
  if (!grants.length) return c.json({ error: 'forbidden' }, 403);
  return c.json({ uid: c.get('uid'), grants });
});
