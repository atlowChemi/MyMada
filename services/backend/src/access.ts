import { fail } from './http.ts';

export const permissions = [
  'chat:view',
  'chat:view_all',
  'chat:reply',
  'chat:delete',
  'dispatch:read',
  'codes:view',
  'codes:approve',
  'admin_permissions:view',
  'admin_permissions:add',
  'admin_permissions:delete',
] as const;
export type Permission = (typeof permissions)[number];

export const hasGrant = `EXISTS (SELECT 1 FROM user_permissions
  WHERE user_uid = ? AND permission = ?)`;

export async function requireGrant(
  db: D1Database,
  uid: string,
  ...required: [Permission, ...Permission[]]
) {
  const allowed = await db
    .prepare(`SELECT 1 WHERE NOT EXISTS (
    SELECT 1 FROM json_each(?) AS requested WHERE NOT EXISTS (
      SELECT 1 FROM user_permissions WHERE user_uid=? AND permission=requested.value
    )
  )`)
    .bind(JSON.stringify(required), uid)
    .first();
  if (!allowed) {
    fail(403, 'forbidden');
  }
}
