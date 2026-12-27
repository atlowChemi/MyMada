CREATE TABLE alert_incidents (
  id TEXT PRIMARY KEY NOT NULL,
  environment TEXT NOT NULL CHECK(environment IN ('development','staging','production')),
  target_key TEXT NOT NULL CHECK(length(target_key)=64),
  channel TEXT NOT NULL CHECK(channel IN ('email','fcm','unknown')),
  event TEXT NOT NULL CHECK(event IN ('activation','invitation','activation_approved','chat_message','activation_request','dictionary_submission','unknown')),
  job_id TEXT CHECK(length(job_id)=36),
  installation_id TEXT CHECK(length(installation_id)=36),
  first_at INTEGER NOT NULL,
  last_at INTEGER NOT NULL,
  occurrences INTEGER NOT NULL DEFAULT 1 CHECK(occurrences>0),
  state TEXT NOT NULL DEFAULT 'open' CHECK(state IN ('open','resolved','dismissed')),
  resolved_at INTEGER,
  notify_at INTEGER,
  CHECK((state='open')=(resolved_at IS NULL)),
  CHECK(state='open' OR notify_at IS NULL),
  CHECK((event='unknown')=(job_id IS NULL))
) STRICT;
CREATE TABLE alert_occurrences (
  delivery_key TEXT PRIMARY KEY NOT NULL CHECK(length(delivery_key)=64),
  incident_id TEXT NOT NULL REFERENCES alert_incidents(id),
  source TEXT NOT NULL CHECK(source IN ('dlq','provider')),
  reason TEXT NOT NULL CHECK(reason IN ('unknown','malformed','exhausted','permanent','configuration')),
  occurred_at INTEGER NOT NULL,
  attempts INTEGER CHECK(attempts>0)
) STRICT;
drop trigger admin_chat_notification;
drop trigger installation_chat_access;
drop trigger activated_user_chat_access;
drop trigger activated_dispatch_permission;
CREATE TABLE new_user_permissions (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  permission TEXT NOT NULL CHECK (permission IN (
    'codes:view','codes:approve','admin_permissions:view','admin_permissions:add',
    'admin_permissions:delete','admin_permissions:invite','dispatch:read',
    'chat:view','chat:view_all','chat:reply','chat:delete','dictionary:view','dictionary:approve','vitals:write','alert:view'
  )),
  PRIMARY KEY(user_uid,permission)
) STRICT;
insert into new_user_permissions (rowid, user_uid, permission) select rowid, user_uid, permission from user_permissions;
drop table user_permissions;
alter table new_user_permissions rename to user_permissions;
CREATE TRIGGER activated_dispatch_permission
AFTER UPDATE OF activated_at ON access_requests
WHEN OLD.activated_at IS NULL AND NEW.activated_at IS NOT NULL
BEGIN
  INSERT INTO user_permissions(user_uid,permission)
  VALUES(NEW.installation_uid,'dispatch:read') ON CONFLICT DO NOTHING;
  UPDATE users SET permissions_revision=lower(hex(randomblob(16)))
  WHERE firebase_uid=NEW.installation_uid AND changes()=1;
END;
create trigger admin_chat_notification AFTER INSERT ON chat_messages
WHEN NEW.sender_kind='installation' AND NEW.legacy_key IS NULL AND NEW.deleted_at IS NULL BEGIN
  INSERT INTO chat_notifications(message_id,installation_id,owner_uid)
  SELECT NEW.id,d.installation_id,d.user_uid FROM user_devices d
  JOIN user_permissions p ON p.user_uid=d.user_uid AND p.permission='chat:view_all'
  JOIN users u ON u.firebase_uid=d.user_uid AND u.state='active'
  WHERE d.app='admin';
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
WHEN (NEW.permission IN ('codes:approve','dictionary:approve') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid
    AND permission=replace(NEW.permission,':approve',':view')
)) OR (NEW.permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='admin_permissions:view'
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;
create index alert_due ON alert_incidents(notify_at,id) WHERE notify_at IS NOT NULL;
create index alert_expired ON alert_incidents(resolved_at,id) WHERE resolved_at IS NOT NULL;
create index alert_history ON alert_occurrences(incident_id,occurred_at,delivery_key);
create index alert_open ON alert_incidents(last_at,id) WHERE state='open';
create unique index alert_target ON alert_incidents(environment,target_key) WHERE state='open';
