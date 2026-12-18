import { Hono } from 'hono';
import type { ApiEnv } from './http.ts';
import { codes } from './admin/codes.ts';
import { permissionRoutes } from './admin/permissions.ts';
import { session } from './admin/session.ts';
import { invitations } from './admin/invitations.ts';
import { directory } from './admin/directory.ts';

export const admin = new Hono<ApiEnv>();
admin.route('/codes', codes);
admin.route('/permissions', permissionRoutes);
admin.route('/session', session);
admin.route('/invitations', invitations);
admin.route('/directory', directory);
