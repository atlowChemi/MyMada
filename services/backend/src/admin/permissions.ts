import {
  listUsers,
  getUser,
  snapshot,
  claimRevision,
  removeGrant,
  addGrant,
  audit,
} from '@mymada/db/admin-permissions';
import { listGrants } from '@mymada/db/permissions';
import { batch } from 'reylo';
import { authenticatedRoutes, fail, object, text } from '../http.ts';
import { requireGrant, validatePermissions, type Permission } from '../access.ts';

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
  const results = await listUsers.run(c.env.DB, { actor, after: after ?? '' });
  const rows = results.slice(0, 50);
  return c.json({
    users: rows.map((row) => ({ ...row, permissions: JSON.parse(row.permissions!) })),
    next: results.length > 50 ? rows.at(-1)!.uid : null,
  });
});

permissionRoutes.get('/:uid', async (c) => {
  const actor = c.get('uid');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view');
  const row = await getUser.run(c.env.DB, { actor, target: c.req.param('uid') });
  if (!row) fail(404, 'user_not_found');
  const results = await listGrants.run(c.env.DB, { uid: actor });
  return c.json({
    ...row,
    actor_uid: actor,
    actor_permissions: results.map((grant) => grant.permission),
  });
});

permissionRoutes.put('/:uid', async (c) => {
  const actor = c.get('uid');
  const target = text(c.req.param('uid'), 128);
  if (target === actor) fail(403, 'self_modification_forbidden');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view');
  const body = object(await c.req.json(), [
    'permissions',
    'revision',
    'revoke_alert_view',
    'revoke_alert_resolve',
  ]);
  for (const flag of [body.revoke_alert_view, body.revoke_alert_resolve])
    if (flag !== undefined && typeof flag !== 'boolean') fail(400, 'invalid_permissions');
  if (
    body.revision !== undefined &&
    (typeof body.revision !== 'string' || body.revision.length > 36)
  )
    fail(400, 'invalid_revision');
  const grants = validatePermissions(body.permissions);
  const old = await snapshot.run(c.env.DB, { target });
  if (!old) fail(404, 'user_not_found');
  if (body.revision !== undefined && body.revision !== old.permissions_revision)
    fail(409, 'permissions_changed_retry');
  const previous = old.grants as Permission[];
  const added = grants.filter((p) => !previous.includes(p));
  const removed = previous.filter((p) => !grants.includes(p));
  // A full-set replacement from an older editor may omit grants it cannot display.
  if (
    (removed.includes('alert:view') &&
      (body.revoke_alert_view !== true || body.revision === undefined)) ||
    (removed.includes('alert:resolve') &&
      (body.revoke_alert_resolve !== true || body.revision === undefined))
  )
    fail(409, 'permissions_changed_retry');
  const required: [Permission, ...Permission[]] = ['admin_permissions:view', ...added];
  if (added.length) required.push('admin_permissions:add');
  if (removed.length) required.push('admin_permissions:delete');
  await requireGrant(c.env.DB, actor, ...required);
  const revision = crypto.randomUUID();
  // Every write depends on claiming this revision with the full grant set still live.
  const priority = (p: Permission) => (p.endsWith(':view') ? 0 : 1);
  const [claimed] = await batch(c.env.DB, [
    claimRevision.bindParams({
      actor,
      target,
      revision,
      previous: old.permissions_revision,
      required: JSON.stringify(required),
    }),
    ...removed
      .sort((a, b) => priority(b) - priority(a))
      .map((grant) => removeGrant.bindParams({ target, revision, grant })),
    ...added
      .sort((a, b) => priority(a) - priority(b))
      .map((grant) => addGrant.bindParams({ target, revision, grant })),
    audit.bindParams({
      revision,
      actor,
      target,
      previous: JSON.stringify(previous),
      permissions: JSON.stringify(grants),
    }),
  ]);
  if (!claimed) fail(409, 'permissions_changed_retry');
  return c.json({ uid: target, permissions: [...grants].sort(), revision });
});
