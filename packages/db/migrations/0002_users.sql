CREATE TABLE users (
  firebase_uid TEXT PRIMARY KEY NOT NULL CHECK (length(firebase_uid) BETWEEN 1 AND 128),
  name TEXT CHECK (name IS NULL OR length(trim(name)) BETWEEN 1 AND 200),
  email TEXT CHECK (email IS NULL OR length(trim(email)) BETWEEN 3 AND 254),
  permissions_revision TEXT NOT NULL DEFAULT ''
) STRICT;

CREATE TABLE user_permissions (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  permission TEXT NOT NULL CHECK (permission IN (
    'codes:view', 'codes:approve', 'admin_permissions:view',
    'admin_permissions:add', 'admin_permissions:delete'
  )),
  PRIMARY KEY (user_uid, permission)
) STRICT;

CREATE TRIGGER user_permissions_prerequisite
BEFORE INSERT ON user_permissions
WHEN (NEW.permission = 'codes:approve' AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='codes:view'
)) OR (NEW.permission IN ('admin_permissions:add', 'admin_permissions:delete') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='admin_permissions:view'
))
BEGIN
  SELECT RAISE(ABORT, 'missing_permission_prerequisite');
END;

CREATE TRIGGER user_permissions_keep_prerequisite
BEFORE DELETE ON user_permissions
WHEN (OLD.permission = 'codes:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission='codes:approve'
)) OR (OLD.permission = 'admin_permissions:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission IN ('admin_permissions:add', 'admin_permissions:delete')
))
BEGIN
  SELECT RAISE(ABORT, 'missing_permission_prerequisite');
END;

CREATE TRIGGER user_permissions_no_update
BEFORE UPDATE ON user_permissions
BEGIN
  SELECT RAISE(ABORT, 'replace_permission_with_delete_insert');
END;

CREATE TABLE user_devices (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  installation_id TEXT NOT NULL CHECK (length(installation_id)=36),
  fcm_token TEXT NOT NULL UNIQUE CHECK (length(fcm_token) BETWEEN 1 AND 4096),
  updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
  PRIMARY KEY (user_uid, installation_id),
  UNIQUE (installation_id)
) STRICT;

-- Ciphertext only: credential issuance and review commit with a retryable intent.
-- Delivery/attempt tracking and invalid FCM token cleanup follow in #299.
CREATE TABLE activation_emails (
  request_id TEXT PRIMARY KEY NOT NULL REFERENCES access_requests(id),
  encrypted_payload TEXT NOT NULL,
  created_at INTEGER NOT NULL
) STRICT;
