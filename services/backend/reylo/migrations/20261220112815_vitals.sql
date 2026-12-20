DROP TRIGGER installation_chat_access;
DROP TRIGGER activated_user_chat_access;
DROP TRIGGER activated_dispatch_permission;
CREATE TABLE new_user_permissions (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  permission TEXT NOT NULL CHECK (permission IN (
    'codes:view','codes:approve','admin_permissions:view','admin_permissions:add',
    'admin_permissions:delete','admin_permissions:invite','dispatch:read',
    'chat:view','chat:view_all','chat:reply','chat:delete','dictionary:view','dictionary:approve','vitals:write'
  )),
  PRIMARY KEY(user_uid,permission)
) STRICT;
INSERT INTO new_user_permissions (rowid, user_uid, permission) SELECT rowid, user_uid, permission FROM user_permissions;
DROP TABLE user_permissions;
ALTER TABLE new_user_permissions RENAME TO user_permissions;
CREATE TRIGGER activated_dispatch_permission
AFTER UPDATE OF activated_at ON access_requests
WHEN OLD.activated_at IS NULL AND NEW.activated_at IS NOT NULL
BEGIN
  INSERT INTO user_permissions(user_uid,permission)
  VALUES(NEW.installation_uid,'dispatch:read') ON CONFLICT DO NOTHING;
  UPDATE users SET permissions_revision=lower(hex(randomblob(16)))
  WHERE firebase_uid=NEW.installation_uid AND changes()=1;
END;
CREATE TRIGGER activated_user_chat_access AFTER UPDATE OF state ON users
WHEN OLD.state='pending' AND NEW.state='active'
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;
CREATE TRIGGER active_user_permission BEFORE INSERT ON user_permissions
WHEN NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=NEW.user_uid AND state='active')
BEGIN SELECT RAISE(ABORT,'active_user_required'); END;
CREATE TRIGGER installation_chat_access AFTER INSERT ON users
WHEN NEW.state='active'
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;
CREATE TRIGGER user_permissions_keep_prerequisite BEFORE DELETE ON user_permissions
WHEN (OLD.permission IN ('codes:view','dictionary:view') AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid
    AND permission=replace(OLD.permission,':view',':approve')
)) OR (OLD.permission='admin_permissions:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite')
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;
CREATE TRIGGER user_permissions_no_update BEFORE UPDATE ON user_permissions
BEGIN SELECT RAISE(ABORT,'replace_permission_with_delete_insert'); END;
CREATE TRIGGER user_permissions_prerequisite BEFORE INSERT ON user_permissions
WHEN (NEW.permission IN ('codes:approve','dictionary:approve') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid
    AND permission=replace(NEW.permission,':approve',':view')
)) OR (NEW.permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='admin_permissions:view'
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;
CREATE TABLE vitals_revisions (
  revision INTEGER PRIMARY KEY CHECK(revision > 0),
  ranges TEXT NOT NULL CHECK(json_valid(ranges)),
  published_by TEXT REFERENCES users(firebase_uid),
  published_at INTEGER NOT NULL CHECK(published_at >= 0),
  CHECK(published_by IS NOT NULL OR revision = 1)
) STRICT;
CREATE INDEX vitals_publisher ON vitals_revisions(published_by) WHERE published_by IS NOT NULL;
CREATE TRIGGER vitals_no_delete BEFORE DELETE ON vitals_revisions
BEGIN SELECT RAISE(ABORT,'immutable_vitals_revision'); END;
CREATE TRIGGER vitals_no_update BEFORE UPDATE ON vitals_revisions
BEGIN SELECT RAISE(ABORT,'immutable_vitals_revision'); END;

-- Initial public RTDB Vitals snapshot, also bundled in the Android calculator.
INSERT INTO vitals_revisions(revision,ranges,published_at) VALUES(1,'{
  "adult":{"pulse":{"low":60,"high":100},"breathing":{"low":12,"high":20},"systolic":{"low":90,"high":140},"diastolic":{"low":60,"high":90}},
  "child":{"pulse":{"low":90,"high":120},"breathing":{"low":18,"high":30},"systolic":{"low":90,"high":110},"diastolic":{"low":50,"high":80}},
  "baby":{"pulse":{"low":125,"high":130},"breathing":{"low":22,"high":60},"systolic":{"low":60,"high":90},"diastolic":{"low":40,"high":60}}
}',unixepoch()*1000);

-- Same active five-scope administrators as the dictionary bootstrap.
CREATE TABLE vitals_admin_bootstrap (
  uid TEXT PRIMARY KEY NOT NULL,
  revision TEXT NOT NULL UNIQUE
) STRICT;

INSERT INTO vitals_admin_bootstrap
SELECT p.user_uid,lower(hex(randomblob(16))) FROM user_permissions p
JOIN users ON firebase_uid=p.user_uid AND state='active'
WHERE p.permission IN (
  'codes:view','codes:approve','admin_permissions:view','admin_permissions:add','admin_permissions:delete'
) AND NOT EXISTS (
  SELECT 1 FROM permission_audit WHERE actor_uid='migration:20261220112815-vitals' AND target_uid=p.user_uid
) AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=p.user_uid AND permission='vitals:write'
)
GROUP BY p.user_uid HAVING count(*)=5;

INSERT INTO permission_audit(revision,actor_uid,target_uid,previous_permissions,permissions,changed_at)
SELECT revision,'migration:20261220112815-vitals',uid,
  (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=uid),
  '[]',unixepoch()*1000 FROM vitals_admin_bootstrap;

INSERT INTO user_permissions(user_uid,permission)
SELECT uid,'vitals:write' FROM vitals_admin_bootstrap;

UPDATE users SET permissions_revision=(
  SELECT revision FROM vitals_admin_bootstrap WHERE uid=firebase_uid
) WHERE firebase_uid IN (SELECT uid FROM vitals_admin_bootstrap);

UPDATE permission_audit SET permissions=(
  SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=target_uid
) WHERE revision IN (SELECT revision FROM vitals_admin_bootstrap);

DROP TABLE vitals_admin_bootstrap;
