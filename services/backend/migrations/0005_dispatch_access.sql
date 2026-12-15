-- Extend the existing permission vocabulary while preserving grants and constraints.
CREATE TABLE user_permissions_dispatch (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  permission TEXT NOT NULL CHECK (permission IN (
    'codes:view', 'codes:approve', 'admin_permissions:view',
    'admin_permissions:add', 'admin_permissions:delete', 'dispatch:read'
  )),
  PRIMARY KEY (user_uid, permission)
) STRICT;

INSERT INTO user_permissions_dispatch SELECT * FROM user_permissions;
DROP TABLE user_permissions;
ALTER TABLE user_permissions_dispatch RENAME TO user_permissions;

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

INSERT INTO user_permissions(user_uid, permission)
SELECT DISTINCT installation_uid, 'dispatch:read' FROM access_requests
WHERE activated_at IS NOT NULL
ON CONFLICT DO NOTHING;

-- Grant atomically with redemption, alongside the existing access-request triggers.
CREATE TRIGGER activated_dispatch_permission
AFTER UPDATE OF activated_at ON access_requests
WHEN OLD.activated_at IS NULL AND NEW.activated_at IS NOT NULL
BEGIN
  INSERT INTO user_permissions(user_uid, permission)
  VALUES (NEW.installation_uid, 'dispatch:read') ON CONFLICT DO NOTHING;
  UPDATE users SET permissions_revision=lower(hex(randomblob(16)))
  WHERE firebase_uid=NEW.installation_uid AND changes()=1;
END;
