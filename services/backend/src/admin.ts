import { Hono } from 'hono';
import type { ApiEnv } from './http.ts';
import { codes } from './admin/codes.ts';
import { permissionRoutes } from './admin/permissions.ts';

export const admin = new Hono<ApiEnv>();
admin.route('/codes', codes);
admin.route('/permissions', permissionRoutes);
