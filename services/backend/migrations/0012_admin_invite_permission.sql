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
