import { fail } from './http.ts';

export const permissions = [
  'codes:view',
  'codes:approve',
  'admin_permissions:view',
  'admin_permissions:add',
  'admin_permissions:delete',
] as const;
export type Permission = (typeof permissions)[number];

export const hasGrant = `EXISTS (SELECT 1 FROM user_permissions
  WHERE user_uid = ? AND permission = ?)`;

export async function requireGrant(db: D1Database, uid: string, permission: Permission) {
  if (!(await db.prepare(`SELECT 1 WHERE ${hasGrant}`).bind(uid, permission).first())) {
    fail(403, 'forbidden');
  }
}
