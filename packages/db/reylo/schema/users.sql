CREATE TABLE permission_audit (
  revision TEXT PRIMARY KEY NOT NULL,
  actor_uid TEXT NOT NULL,
  target_uid TEXT NOT NULL,
  previous_permissions TEXT NOT NULL,
  permissions TEXT NOT NULL,
  changed_at INTEGER NOT NULL
) STRICT;

CREATE TABLE "users" (
  id TEXT PRIMARY KEY NOT NULL DEFAULT (lower(hex(randomblob(16)))) CHECK(length(id)=32),
  firebase_uid TEXT UNIQUE CHECK(firebase_uid IS NULL OR length(firebase_uid) BETWEEN 1 AND 128),
  state TEXT NOT NULL DEFAULT 'active' CHECK(state IN ('pending','active')),
  invited_email TEXT,
  name TEXT CHECK(name IS NULL OR length(trim(name)) BETWEEN 1 AND 200),
  email TEXT CHECK(email IS NULL OR length(trim(email)) BETWEEN 3 AND 254),
  permissions_revision TEXT NOT NULL DEFAULT '',
  directory_permissions TEXT CHECK(directory_permissions IS NULL OR json_valid(directory_permissions)),
  CHECK((state='pending' AND firebase_uid IS NULL AND invited_email IS NOT NULL)
    OR (state='active' AND firebase_uid IS NOT NULL))
) STRICT;

CREATE TABLE installation_recovery (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  installation_id TEXT NOT NULL,
  verifier TEXT NOT NULL UNIQUE,
  auth_time INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  PRIMARY KEY (user_uid, installation_id)
) STRICT;

CREATE TABLE user_devices (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  installation_id TEXT NOT NULL CHECK (length(installation_id)=36),
  fcm_token TEXT NOT NULL UNIQUE CHECK (length(fcm_token) BETWEEN 1 AND 4096),
  updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
  app TEXT NOT NULL DEFAULT 'mymada' CHECK (app IN ('mymada','admin')),
  PRIMARY KEY (user_uid, installation_id),
  UNIQUE (installation_id)
) STRICT;

CREATE TABLE user_identity_audit (
  revision TEXT PRIMARY KEY NOT NULL,
  source_id TEXT NOT NULL,
  target_id TEXT NOT NULL REFERENCES users(id),
  firebase_uid TEXT NOT NULL,
  invitation_id TEXT NOT NULL REFERENCES admin_invitations(id),
  actor_uid TEXT NOT NULL,
  changed_at INTEGER NOT NULL
) STRICT;

CREATE TABLE "user_permissions" (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  permission TEXT NOT NULL CHECK (permission IN (
    'codes:view','codes:approve','admin_permissions:view','admin_permissions:add',
    'admin_permissions:delete','admin_permissions:invite','dispatch:read',
    'chat:view','chat:view_all','chat:reply','chat:delete','dictionary:view','dictionary:approve','vitals:write','alert:view','alert:resolve'
  )),
  PRIMARY KEY(user_uid,permission)
) STRICT;

CREATE INDEX admin_review_devices ON user_devices(app,installation_id,user_uid) WHERE app='admin';
CREATE INDEX alert_viewers ON user_permissions(user_uid) WHERE permission='alert:view';

create unique index pending_user_email ON users(invited_email) WHERE state='pending';
CREATE INDEX admin_directory ON users(id) WHERE directory_permissions IS NOT NULL OR state='pending';

CREATE INDEX user_identity_audit_target ON user_identity_audit(target_id);
CREATE INDEX user_identity_audit_invitation ON user_identity_audit(invitation_id);

CREATE TRIGGER activated_user_chat_access AFTER UPDATE OF state ON users
WHEN OLD.state='pending' AND NEW.state='active'
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;

CREATE TRIGGER active_user_permission BEFORE INSERT ON user_permissions
WHEN NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=NEW.user_uid AND state='active')
BEGIN SELECT RAISE(ABORT,'active_user_required'); END;

CREATE TRIGGER installation_chat_access AFTER INSERT ON users
WHEN NEW.state='active'
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;

CREATE TRIGGER user_identity_immutable BEFORE UPDATE OF id,firebase_uid,state ON users
WHEN NEW.id<>OLD.id OR (OLD.state='active' AND
  (NEW.state<>'active' OR NEW.firebase_uid IS NOT OLD.firebase_uid))
BEGIN SELECT RAISE(ABORT,'user_identity_immutable'); END;

CREATE TRIGGER user_permissions_keep_prerequisite BEFORE DELETE ON user_permissions
WHEN (OLD.permission='alert:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission='alert:resolve'
)) OR (OLD.permission IN ('codes:view','dictionary:view') AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid
    AND permission=replace(OLD.permission,':view',':approve')
)) OR (OLD.permission='admin_permissions:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite')
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;

CREATE TRIGGER user_permissions_no_update BEFORE UPDATE ON user_permissions
BEGIN SELECT RAISE(ABORT,'replace_permission_with_delete_insert'); END;

-- Only admins have a directory projection. Recompute from the current grants
-- in the same transaction, including imports and direct grant revocations.
CREATE TRIGGER directory_grant AFTER INSERT ON user_permissions
WHEN NEW.permission NOT IN ('chat:view','dispatch:read') OR EXISTS (
  SELECT 1 FROM users WHERE firebase_uid=NEW.user_uid AND directory_permissions IS NOT NULL
)
BEGIN
  UPDATE users SET directory_permissions=(
    SELECT json_group_array(permission ORDER BY permission) FROM user_permissions WHERE user_uid=NEW.user_uid
  ) WHERE firebase_uid=NEW.user_uid;
END;

CREATE TRIGGER directory_revoke AFTER DELETE ON user_permissions
BEGIN
  UPDATE users SET directory_permissions=(
    SELECT json_group_array(permission ORDER BY permission) FROM user_permissions WHERE user_uid=OLD.user_uid
    HAVING count(*) FILTER (WHERE permission NOT IN ('chat:view','dispatch:read'))>0
  ) WHERE firebase_uid=OLD.user_uid AND directory_permissions IS NOT NULL;
END;

CREATE TRIGGER user_permissions_prerequisite BEFORE INSERT ON user_permissions
WHEN (NEW.permission='alert:resolve' AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='alert:view'
)) OR (NEW.permission IN ('codes:approve','dictionary:approve') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid
    AND permission=replace(NEW.permission,':approve',':view')
)) OR (NEW.permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='admin_permissions:view'
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;
