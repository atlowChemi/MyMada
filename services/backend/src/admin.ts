import { Hono } from 'hono';
import type { ApiEnv } from './http.ts';
import { codes } from './admin/codes.ts';
import { permissionRoutes } from './admin/permissions.ts';
import { authenticatedRoutes } from './http.ts';
import { permissions } from './access.ts';

export const admin = new Hono<ApiEnv>();
admin.route('/codes', codes);
admin.route('/permissions', permissionRoutes);

const session = authenticatedRoutes();
session.get('/', async (c) => {
  const { results } = await c.env.DB.prepare(
    'SELECT permission FROM user_permissions WHERE user_uid=? ORDER BY permission',
  )
    .bind(c.get('uid'))
    .all<{ permission: string }>();
  const grants = results
    .map((row) => row.permission)
    .filter((grant) =>
      permissions.some((permission) => permission !== 'dispatch:read' && permission === grant),
    );
  c.header('Cache-Control', 'no-store');
  if (!grants.length) return c.json({ error: 'forbidden' }, 403);
  return c.json({ uid: c.get('uid'), grants });
});
admin.route('/session', session);
