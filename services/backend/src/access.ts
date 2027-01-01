import { hasGrants } from '@mymada/db/permissions';
import { fail } from './http.ts';

export const permissions = [
  'alert:view',
  'alert:resolve',
  'chat:view',
  'chat:view_all',
  'chat:reply',
  'chat:delete',
  'dispatch:read',
  'codes:view',
  'codes:approve',
  'dictionary:view',
  'dictionary:approve',
  'vitals:write',
  'admin_permissions:view',
  'admin_permissions:add',
  'admin_permissions:delete',
  'admin_permissions:invite',
] as const;
export type Permission = (typeof permissions)[number];

export function validatePermissions(value: unknown): Permission[] {
  if (
    !Array.isArray(value) ||
    value.length > permissions.length ||
    value.some((p) => !permissions.includes(p)) ||
    new Set(value).size !== value.length
  )
    fail(400, 'invalid_permissions');
  const grants = value as Permission[];
  if (
    (grants.includes('alert:resolve') && !grants.includes('alert:view')) ||
    (grants.includes('codes:approve') && !grants.includes('codes:view')) ||
    (grants.includes('dictionary:approve') && !grants.includes('dictionary:view')) ||
    (grants.some(
      (p) =>
        p === 'admin_permissions:add' ||
        p === 'admin_permissions:delete' ||
        p === 'admin_permissions:invite',
    ) &&
      !grants.includes('admin_permissions:view'))
  )
    fail(400, 'missing_permission_prerequisite');
  return grants;
}

export async function requireGrant(
  db: D1Database,
  uid: string,
  ...required: [Permission, ...Permission[]]
) {
  const { allowed } = await hasGrants.run(db, { uid, required: JSON.stringify(required) });
  if (!allowed) {
    fail(403, 'forbidden');
  }
}
