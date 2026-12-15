CREATE TABLE user_permissions_chat (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  permission TEXT NOT NULL CHECK (permission IN (
    'codes:view','codes:approve','admin_permissions:view','admin_permissions:add',
    'admin_permissions:delete','dispatch:read','chat:view','chat:view_all','chat:reply','chat:delete'
  )),
  PRIMARY KEY(user_uid,permission)
) STRICT;

INSERT INTO user_permissions_chat SELECT * FROM user_permissions;
DROP TRIGGER activated_dispatch_permission;
DROP TABLE user_permissions;
ALTER TABLE user_permissions_chat RENAME TO user_permissions;

CREATE TRIGGER activated_dispatch_permission
AFTER UPDATE OF activated_at ON access_requests
WHEN OLD.activated_at IS NULL AND NEW.activated_at IS NOT NULL
BEGIN
  INSERT INTO user_permissions(user_uid,permission)
  VALUES(NEW.installation_uid,'dispatch:read') ON CONFLICT DO NOTHING;
  UPDATE users SET permissions_revision=lower(hex(randomblob(16)))
  WHERE firebase_uid=NEW.installation_uid AND changes()=1;
END;

CREATE TRIGGER user_permissions_prerequisite BEFORE INSERT ON user_permissions
WHEN (NEW.permission='codes:approve' AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='codes:view'
)) OR (NEW.permission IN ('admin_permissions:add','admin_permissions:delete') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='admin_permissions:view'
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;

CREATE TRIGGER user_permissions_keep_prerequisite BEFORE DELETE ON user_permissions
WHEN (OLD.permission='codes:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission='codes:approve'
)) OR (OLD.permission='admin_permissions:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission IN ('admin_permissions:add','admin_permissions:delete')
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;

CREATE TRIGGER user_permissions_no_update BEFORE UPDATE ON user_permissions
BEGIN SELECT RAISE(ABORT,'replace_permission_with_delete_insert'); END;

-- The verified legacy-admin bootstrap granted these five administrative scopes.
-- Snapshot that existing policy ONCE; dispatch:read alone is never an admin.
INSERT INTO user_permissions(user_uid,permission)
SELECT user_uid,scope.value FROM (
  SELECT user_uid FROM user_permissions WHERE permission IN (
    'codes:view','codes:approve','admin_permissions:view','admin_permissions:add','admin_permissions:delete'
  ) GROUP BY user_uid HAVING count(*)=5
) CROSS JOIN json_each('["chat:view_all","chat:reply","chat:delete"]') scope;

INSERT INTO user_permissions SELECT firebase_uid,'chat:view' FROM users;

UPDATE users SET permissions_revision=lower(hex(randomblob(16)));

CREATE TRIGGER installation_chat_access AFTER INSERT ON users
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;

CREATE TABLE chat_rooms (
  id TEXT PRIMARY KEY NOT NULL,
  owner_uid TEXT UNIQUE REFERENCES users(firebase_uid),
  name TEXT,
  created_at INTEGER NOT NULL,
  last_sent_at INTEGER,
  seen_by_admin INTEGER CHECK(seen_by_admin IN (0,1)),
  legacy_hash TEXT UNIQUE,
  claimed_at INTEGER,
  CHECK(owner_uid IS NOT NULL OR legacy_hash IS NOT NULL)
) STRICT;

CREATE TABLE chat_messages (
  id TEXT PRIMARY KEY NOT NULL,
  room_id TEXT NOT NULL REFERENCES chat_rooms(id),
  text TEXT NOT NULL,
  sender_kind TEXT NOT NULL CHECK(sender_kind IN ('installation','admin','legacy_unknown')),
  sender_uid TEXT,
  sent_at INTEGER,
  legacy_sender TEXT,
  legacy_key TEXT,
  whats_app INTEGER NOT NULL DEFAULT 0 CHECK(whats_app IN (0,1)),
  deleted_at INTEGER,
  deleted_by TEXT,
  CHECK((deleted_at IS NULL)=(deleted_by IS NULL)),
  CHECK(legacy_key IS NOT NULL OR (sender_uid IS NOT NULL AND sent_at IS NOT NULL))
) STRICT;

CREATE INDEX chat_messages_room_time ON chat_messages(room_id,sent_at,id);

CREATE INDEX chat_messages_deleted ON chat_messages(deleted_at) WHERE deleted_at IS NOT NULL;

-- Small permanent receipts retain IDs/hashes, not message bodies. They prevent a
-- new commit/client replaying an old operation after sync log or message GC.
CREATE TABLE chat_operations (
  id TEXT PRIMARY KEY NOT NULL,
  actor_uid TEXT NOT NULL,
  input_hash TEXT NOT NULL,
  result TEXT NOT NULL,
  created_at INTEGER NOT NULL
) STRICT;

CREATE INDEX chat_operations_rate ON chat_operations(actor_uid,created_at);

CREATE TABLE chat_claims (
  owner_uid TEXT PRIMARY KEY NOT NULL REFERENCES users(firebase_uid),
  legacy_hash TEXT NOT NULL UNIQUE,
  claimed_at INTEGER NOT NULL
) STRICT;

CREATE TABLE chat_import_records (
  id TEXT PRIMARY KEY NOT NULL,
  source_hash TEXT NOT NULL
) STRICT;

CREATE TRIGGER chat_import_immutable BEFORE UPDATE ON chat_import_records
WHEN OLD.source_hash<>NEW.source_hash
BEGIN SELECT RAISE(ABORT,'legacy_source_changed'); END;

CREATE TABLE chat_sync_outbox (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  table_name TEXT NOT NULL,
  row_id TEXT NOT NULL
) STRICT;

CREATE TRIGGER chat_room_insert AFTER INSERT ON chat_rooms BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_rooms',NEW.id);
END;

CREATE TRIGGER chat_room_update AFTER UPDATE ON chat_rooms BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_rooms',NEW.id);
END;

CREATE TRIGGER chat_message_insert AFTER INSERT ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',NEW.id);
END;

CREATE TRIGGER chat_message_update AFTER UPDATE ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',NEW.id);
END;

CREATE TRIGGER chat_message_delete AFTER DELETE ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',OLD.id);
END;

CREATE TABLE chat_notifications (
  message_id TEXT NOT NULL,
  installation_id TEXT NOT NULL,
  owner_uid TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  next_attempt_at INTEGER NOT NULL DEFAULT 0,
  lease_id TEXT,
  lease_until INTEGER NOT NULL DEFAULT 0,
  completed_at INTEGER,
  outcome TEXT,
  PRIMARY KEY(message_id,installation_id)
) STRICT;

CREATE INDEX chat_notifications_due ON chat_notifications(next_attempt_at)
WHERE completed_at IS NULL AND attempts<10;

CREATE TRIGGER chat_reply_notification AFTER INSERT ON chat_messages
WHEN NEW.sender_kind='admin' AND NEW.legacy_key IS NULL BEGIN
  INSERT INTO chat_notifications(message_id,installation_id,owner_uid)
  SELECT NEW.id,d.installation_id,d.user_uid FROM user_devices d
  JOIN chat_rooms r ON r.owner_uid=d.user_uid WHERE r.id=NEW.room_id;
END;
