import { Hono } from 'hono';
import type { ApiEnv } from './http.ts';
import { codes } from './admin/codes.ts';
import { alerts } from './admin/alerts.ts';
import { permissionRoutes } from './admin/permissions.ts';
import { session } from './admin/session.ts';
import { invitations } from './admin/invitations.ts';
import { users } from './admin/users.ts';
import { chats } from './admin/chats.ts';
import { adminVitals } from './vitals.ts';

export const admin = new Hono<ApiEnv>();
admin.use('/alerts/*', async (c, next) => {
  await next();
  c.header('Cache-Control', 'no-store');
});
admin.route('/alerts', alerts);
admin.route('/codes', codes);
admin.route('/permissions', permissionRoutes);
admin.route('/session', session);
admin.route('/invitations', invitations);
admin.route('/users', users);
admin.route('/chats', chats);
admin.route('/vitals', adminVitals);
