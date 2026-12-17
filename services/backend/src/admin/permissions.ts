import { authenticatedRoutes, fail, object, text } from '../http.ts';
import { hasGrant, requireGrant, permissions, type Permission } from '../access.ts';
import { adminPermissions } from './session.ts';

export const permissionRoutes = authenticatedRoutes();

permissionRoutes.use('*', async (c, next) => {
  c.header('Cache-Control', 'no-store');
  await next();
});

permissionRoutes.get('/', async (c) => {
  const actor = c.get('uid');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view');
  const after = c.req.query('after');
  if (after !== undefined && (!after.length || after.length > 128)) fail(400, 'invalid_cursor');
  const { results } = await c.env.DB.prepare(
    `SELECT firebase_uid AS uid, name, email, permissions_revision AS revision,
      (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=users.firebase_uid) AS permissions
     FROM users WHERE firebase_uid > ? AND ${hasGrant}
       AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=users.firebase_uid
         AND permission IN (${adminPermissions.map(() => '?').join(',')}))
     ORDER BY firebase_uid LIMIT 51`,
  )
    .bind(after ?? '', actor, 'admin_permissions:view', ...adminPermissions)
    .all<{
      uid: string;
      name: string | null;
      email: string | null;
      revision: string;
      permissions: string;
    }>();
  const rows = results
    .slice(0, 50)
    .map((row) => ({ ...row, permissions: JSON.parse(row.permissions) as Permission[] }));
  return c.json({ users: rows, next: results.length > 50 ? rows.at(-1)!.uid : null });
});

permissionRoutes.get('/:uid', async (c) => {
  await requireGrant(c.env.DB, c.get('uid'), 'admin_permissions:view');
  const row = await c.env.DB.prepare(
    `SELECT firebase_uid AS uid, name, email, permissions_revision AS revision,
      (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=users.firebase_uid) AS permissions
     FROM users WHERE firebase_uid=? AND ${hasGrant}`,
  )
    .bind(c.req.param('uid'), c.get('uid'), 'admin_permissions:view')
    .first<{
      uid: string;
      name: string | null;
      email: string | null;
      revision: string;
      permissions: string;
    }>();
  if (!row) fail(404, 'user_not_found');
  const { results } = await c.env.DB.prepare(
    'SELECT permission FROM user_permissions WHERE user_uid=?',
  )
    .bind(c.get('uid'))
    .all<{ permission: Permission }>();
  return c.json({
    ...row,
    permissions: JSON.parse(row.permissions) as Permission[],
    actor_uid: c.get('uid'),
    actor_permissions: results.map((grant) => grant.permission),
  });
});

permissionRoutes.put('/:uid', async (c) => {
  const actor = c.get('uid');
  const target = text(c.req.param('uid'), 128);
  if (target === actor) fail(403, 'self_modification_forbidden');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view');
  const body = object(await c.req.json(), ['permissions', 'revision']);
  if (
    body.revision !== undefined &&
    (typeof body.revision !== 'string' || body.revision.length > 36)
  )
    fail(400, 'invalid_revision');
  if (
    !Array.isArray(body.permissions) ||
    body.permissions.length > permissions.length ||
    body.permissions.some((p) => !permissions.includes(p)) ||
    new Set(body.permissions).size !== body.permissions.length
  )
    fail(400, 'invalid_permissions');
  const grants = body.permissions as Permission[];
  if (
    (grants.includes('codes:approve') && !grants.includes('codes:view')) ||
    (grants.some((p) => p === 'admin_permissions:add' || p === 'admin_permissions:delete') &&
      !grants.includes('admin_permissions:view'))
  )
    fail(400, 'missing_permission_prerequisite');
  const old = await c.env.DB.prepare(`SELECT permissions_revision,
    (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=users.firebase_uid) AS grants
    FROM users WHERE firebase_uid=?`)
    .bind(target)
    .first<{ grants: string; permissions_revision: string }>();
  if (!old) fail(404, 'user_not_found');
  if (body.revision !== undefined && body.revision !== old.permissions_revision)
    fail(409, 'permissions_changed_retry');
  const previous: Permission[] = JSON.parse(old.grants);
  const added = grants.filter((p) => !previous.includes(p));
  const removed = previous.filter((p) => !grants.includes(p));
  const required: [Permission, ...Permission[]] = ['admin_permissions:view', ...added];
  if (added.length) required.push('admin_permissions:add');
  if (removed.length) required.push('admin_permissions:delete');
  await requireGrant(c.env.DB, actor, ...required);
  const revision = crypto.randomUUID();
  // The revision guards every statement in the batch. A failed authorization or
  // stale snapshot cannot delete/insert any grants, even when a DELETE affects zero rows.
  const statements = [
    c.env.DB.prepare(`UPDATE users SET permissions_revision=?
    WHERE firebase_uid=? AND permissions_revision=? AND firebase_uid <> ? AND ${hasGrant}
      AND (?=0 OR ${hasGrant}) AND (?=0 OR ${hasGrant})
      AND NOT EXISTS (SELECT 1 FROM json_each(?) AS requested WHERE NOT EXISTS
        (SELECT 1 FROM user_permissions WHERE user_uid=? AND permission=requested.value))`).bind(
      revision,
      target,
      old.permissions_revision,
      actor,
      actor,
      'admin_permissions:view',
      added.length,
      actor,
      'admin_permissions:add',
      removed.length,
      actor,
      'admin_permissions:delete',
      JSON.stringify(added),
      actor,
    ),
  ];
  // Remove dependents before prerequisites; insert prerequisites before dependents.
  const priority = (p: Permission) => (p.endsWith(':view') ? 0 : 1);
  for (const grant of removed.sort((a, b) => priority(b) - priority(a))) {
    statements.push(
      c.env.DB.prepare(`DELETE FROM user_permissions WHERE user_uid=? AND permission=?
      AND EXISTS (SELECT 1 FROM users WHERE firebase_uid=? AND permissions_revision=?)`).bind(
        target,
        grant,
        target,
        revision,
      ),
    );
  }
  for (const grant of added.sort((a, b) => priority(a) - priority(b))) {
    statements.push(
      c.env.DB.prepare(`INSERT INTO user_permissions(user_uid,permission)
      SELECT ?,? WHERE EXISTS (SELECT 1 FROM users WHERE firebase_uid=? AND permissions_revision=?)`).bind(
        target,
        grant,
        target,
        revision,
      ),
    );
  }
  statements.push(
    c.env.DB.prepare(
      `INSERT INTO permission_audit(revision, actor_uid, target_uid, previous_permissions, permissions, changed_at)
     SELECT ?,?,?,?,?,unixepoch()*1000 WHERE EXISTS
       (SELECT 1 FROM users WHERE firebase_uid=? AND permissions_revision=?)`,
    ).bind(
      revision,
      actor,
      target,
      JSON.stringify(previous),
      JSON.stringify(grants),
      target,
      revision,
    ),
  );
  const results = await c.env.DB.batch(statements);
  if (results[0]!.meta.changes !== 1) fail(409, 'permissions_changed_retry');
  return c.json({ uid: target, permissions: [...grants].sort(), revision });
});
