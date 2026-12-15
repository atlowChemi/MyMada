import { fail } from './http.ts';

export const permissions = [
  'codes:view',
  'codes:approve',
  'admin_permissions:view',
  'admin_permissions:add',
  'admin_permissions:delete',
] as const;
export type Permission = (typeof permissions)[number];

/** Effective installation permission; distinct from administrator management grants. */
export async function requireDispatchRead(db: D1Database, uid: string) {
  const allowed = await db
    .prepare(
      `SELECT 1 WHERE EXISTS (
       SELECT 1 FROM access_requests WHERE installation_uid=? AND activated_at IS NOT NULL
     ) OR EXISTS (SELECT 1 FROM dispatch_legacy_access WHERE installation_uid=?)`,
    )
    .bind(uid, uid)
    .first();
  if (!allowed) fail(403, 'dispatch_read_required');
}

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
