CREATE TABLE admin_invitations (
  id TEXT PRIMARY KEY NOT NULL CHECK (length(id)=36),
  email TEXT NOT NULL CHECK (length(email) BETWEEN 3 AND 254),
  inviter_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  inviter_auth_time INTEGER NOT NULL,
  permissions TEXT NOT NULL CHECK (json_valid(permissions) AND json_type(permissions)='array'),
  token_verifier TEXT NOT NULL CHECK (length(token_verifier)=64),
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL CHECK (expires_at >= 0),
  revision TEXT NOT NULL,
  accepted_uid TEXT REFERENCES users(firebase_uid),
  accepted_at INTEGER,
  revoked_at INTEGER
) STRICT;

CREATE INDEX admin_invitation_pending ON admin_invitations(accepted_at,revoked_at,expires_at);

CREATE TABLE invitation_emails (
  request_id TEXT PRIMARY KEY NOT NULL REFERENCES admin_invitations(id),
  encrypted_payload TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  queued_at INTEGER NOT NULL,
  resend_count INTEGER NOT NULL DEFAULT 0 CHECK (resend_count BETWEEN 0 AND 3),
  attempts INTEGER NOT NULL DEFAULT 0,
  first_attempt_at INTEGER,
  next_attempt_at INTEGER NOT NULL DEFAULT 0,
  lease_until INTEGER NOT NULL DEFAULT 0,
  lease_id TEXT,
  sent_at INTEGER,
  provider_id TEXT,
  last_error TEXT
) STRICT;

CREATE TABLE invitation_operations (
  id TEXT NOT NULL,
  invitation_id TEXT NOT NULL REFERENCES admin_invitations(id),
  actor_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  action TEXT NOT NULL CHECK (action IN ('create','resend','revoke')),
  changed_at INTEGER NOT NULL,
  PRIMARY KEY (invitation_id,id)
) STRICT;

CREATE TABLE user_permissions_invites (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  permission TEXT NOT NULL CHECK (permission IN (
    'codes:view','codes:approve','admin_permissions:view','admin_permissions:add',
    'admin_permissions:delete','admin_permissions:invite','dispatch:read',
    'chat:view','chat:view_all','chat:reply','chat:delete'
  )),
  PRIMARY KEY(user_uid,permission)
) STRICT;

INSERT INTO user_permissions_invites SELECT * FROM user_permissions;
DROP TRIGGER activated_dispatch_permission;
DROP TRIGGER installation_chat_access;
DROP TABLE user_permissions;
ALTER TABLE user_permissions_invites RENAME TO user_permissions;

CREATE TRIGGER activated_dispatch_permission
AFTER UPDATE OF activated_at ON access_requests
WHEN OLD.activated_at IS NULL AND NEW.activated_at IS NOT NULL
BEGIN
  INSERT INTO user_permissions(user_uid,permission)
  VALUES(NEW.installation_uid,'dispatch:read') ON CONFLICT DO NOTHING;
  UPDATE users SET permissions_revision=lower(hex(randomblob(16)))
  WHERE firebase_uid=NEW.installation_uid AND changes()=1;
END;

CREATE TRIGGER installation_chat_access AFTER INSERT ON users
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;

CREATE TRIGGER user_permissions_prerequisite BEFORE INSERT ON user_permissions
WHEN (NEW.permission='codes:approve' AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='codes:view'
)) OR (NEW.permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='admin_permissions:view'
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;

CREATE TRIGGER user_permissions_keep_prerequisite BEFORE DELETE ON user_permissions
WHEN (OLD.permission='codes:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission='codes:approve'
)) OR (OLD.permission='admin_permissions:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite')
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;

CREATE TRIGGER user_permissions_no_update BEFORE UPDATE ON user_permissions
BEGIN SELECT RAISE(ABORT,'replace_permission_with_delete_insert'); END;

-- Exact legacy bootstrap identities, rechecked against fixed containment membership
-- and enabled Firebase Auth accounts. No role-based or future-user auto-grant.
CREATE TABLE admin_invite_bootstrap (
  uid TEXT PRIMARY KEY NOT NULL,
  revision TEXT NOT NULL UNIQUE
) STRICT;

INSERT INTO admin_invite_bootstrap VALUES
  ('BZfFWk2UN2hV1nDc1aDqsQQj9nl2','00110000-0000-4000-8000-000000000001'),
  ('rJqeWYYk7BTPXKfatJAyld6GfRW2','00110000-0000-4000-8000-000000000002'),
  ('tCb6iYLYVgOGCL59fS7sBEW6d493','00110000-0000-4000-8000-000000000003');

-- Fresh nonproduction databases have no bootstrap accounts. Never create identities,
-- restore a removed prerequisite or overwrite an already granted permission.
DELETE FROM admin_invite_bootstrap WHERE
  NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=uid)
  OR NOT EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=uid AND permission='admin_permissions:view')
  OR EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=uid AND permission='admin_permissions:invite')
  OR EXISTS (SELECT 1 FROM permission_audit WHERE permission_audit.revision=admin_invite_bootstrap.revision);

INSERT INTO permission_audit(revision,actor_uid,target_uid,previous_permissions,permissions,changed_at)
SELECT revision,'migration:0011-admin-invite',uid,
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
