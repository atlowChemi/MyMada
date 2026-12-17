-- Exact legacy bootstrap identities, rechecked against fixed containment membership
-- and enabled Firebase Auth accounts. No role-based or future-user auto-grant.
CREATE TABLE admin_invite_bootstrap (
  uid TEXT PRIMARY KEY NOT NULL,
  revision TEXT NOT NULL UNIQUE
) STRICT;

INSERT INTO admin_invite_bootstrap VALUES
  ('BZfFWk2UN2hV1nDc1aDqsQQj9nl2','00130000-0000-4000-8000-000000000001'),
  ('rJqeWYYk7BTPXKfatJAyld6GfRW2','00130000-0000-4000-8000-000000000002'),
  ('tCb6iYLYVgOGCL59fS7sBEW6d493','00130000-0000-4000-8000-000000000003');

-- Fresh nonproduction databases have no bootstrap accounts. Never create identities,
-- restore a removed prerequisite or overwrite an already granted permission.
DELETE FROM admin_invite_bootstrap WHERE
  NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=uid)
  OR NOT EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=uid AND permission='admin_permissions:view')
  OR EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=uid AND permission='admin_permissions:invite')
  OR EXISTS (SELECT 1 FROM permission_audit WHERE permission_audit.revision=admin_invite_bootstrap.revision);

INSERT INTO permission_audit(revision,actor_uid,target_uid,previous_permissions,permissions,changed_at)
SELECT revision,'migration:0013-admin-invite',uid,
  (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=uid),
  '[]',unixepoch()*1000 FROM admin_invite_bootstrap;

INSERT INTO user_permissions(user_uid,permission)
SELECT uid,'admin_permissions:invite' FROM admin_invite_bootstrap;

UPDATE users SET permissions_revision=(
  SELECT revision FROM admin_invite_bootstrap WHERE uid=firebase_uid
) WHERE firebase_uid IN (SELECT uid FROM admin_invite_bootstrap);

UPDATE permission_audit SET permissions=(
  SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=target_uid
) WHERE revision IN (SELECT revision FROM admin_invite_bootstrap);

DROP TABLE admin_invite_bootstrap;
