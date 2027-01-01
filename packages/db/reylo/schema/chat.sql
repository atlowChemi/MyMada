CREATE TABLE chat_import_records (
  id TEXT PRIMARY KEY NOT NULL,
  source_hash TEXT NOT NULL
) STRICT;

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

CREATE TRIGGER alert_chat_accepted AFTER UPDATE OF completed_at ON chat_notifications
WHEN OLD.completed_at IS NULL AND NEW.completed_at IS NOT NULL AND NEW.outcome='accepted'
BEGIN
  INSERT INTO alert_periods(start_at,fcm,fcm_retries)
  VALUES(NEW.completed_at/172800000*172800000,1,NEW.attempts>1)
  ON CONFLICT(start_at) DO UPDATE SET fcm=fcm+1,fcm_retries=fcm_retries+excluded.fcm_retries;
END;

CREATE TRIGGER alert_chat_cleanup AFTER UPDATE OF completed_at ON chat_notifications
WHEN OLD.completed_at IS NULL AND NEW.completed_at IS NOT NULL AND NEW.outcome='unregistered_removed'
BEGIN
  INSERT INTO alert_periods(start_at,stale_removed) VALUES(NEW.completed_at/172800000*172800000,1)
  ON CONFLICT(start_at) DO UPDATE SET stale_removed=stale_removed+1;
END;

CREATE TABLE chat_operations (
  id TEXT PRIMARY KEY NOT NULL,
  actor_uid TEXT NOT NULL,
  input_hash TEXT NOT NULL,
  result TEXT NOT NULL,
  created_at INTEGER NOT NULL
) STRICT;

CREATE TABLE chat_sync_outbox (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  table_name TEXT NOT NULL,
  row_id TEXT NOT NULL
) STRICT;

CREATE TABLE chat_claims (
  owner_uid TEXT PRIMARY KEY NOT NULL REFERENCES users(firebase_uid),
  legacy_hash TEXT NOT NULL UNIQUE,
  claimed_at INTEGER NOT NULL
) STRICT;

CREATE TABLE chat_rooms (
  id TEXT PRIMARY KEY NOT NULL,
  owner_uid TEXT UNIQUE REFERENCES users(firebase_uid),
  name TEXT,
  created_at INTEGER NOT NULL,
  last_sent_at INTEGER,
  seen_by_admin INTEGER CHECK(seen_by_admin IN (0,1)),
  legacy_hash TEXT UNIQUE,
  claimed_at INTEGER,
  visible_sent_at INTEGER,
  CHECK(owner_uid IS NOT NULL OR legacy_hash IS NOT NULL)
) STRICT;

CREATE TABLE "chat_messages" (
  id TEXT PRIMARY KEY NOT NULL,
  room_id TEXT NOT NULL REFERENCES chat_rooms(id),
  text TEXT NOT NULL,
  sender_kind TEXT NOT NULL CHECK(sender_kind IN ('installation','admin')),
  sender_uid TEXT,
  sent_at INTEGER,
  legacy_sender TEXT,
  legacy_key TEXT,
  deleted_at INTEGER,
  deleted_by TEXT,
  CHECK((deleted_at IS NULL)=(deleted_by IS NULL)),
  CHECK(legacy_key IS NOT NULL OR (sender_uid IS NOT NULL AND sent_at IS NOT NULL))
) STRICT;

CREATE INDEX chat_rooms_claimed ON chat_rooms(claimed_at,id);

CREATE INDEX chat_rooms_activity ON chat_rooms(coalesce(visible_sent_at,last_sent_at,created_at),id)
WHERE claimed_at IS NULL;

CREATE INDEX chat_rooms_unread ON chat_rooms(seen_by_admin) WHERE claimed_at IS NULL AND seen_by_admin=0;

CREATE INDEX chat_messages_deleted ON chat_messages(deleted_at) WHERE deleted_at IS NOT NULL;

CREATE INDEX chat_messages_history ON chat_messages(room_id,deleted_at,coalesce(sent_at,-1),id);

CREATE INDEX chat_messages_latest ON chat_messages(room_id,sent_at,id) WHERE deleted_at IS NULL;

-- Room ordering uses the latest visible timestamp, falling back to room metadata.
-- History pagination separately treats undated legacy messages as time -1.
CREATE TRIGGER chat_visible_insert AFTER INSERT ON chat_messages
WHEN NEW.deleted_at IS NULL AND NEW.sent_at IS NOT NULL BEGIN
  UPDATE chat_rooms SET visible_sent_at=NEW.sent_at WHERE id=NEW.room_id
    AND (visible_sent_at IS NULL OR visible_sent_at<NEW.sent_at);
END;

CREATE TRIGGER chat_visible_delete AFTER DELETE ON chat_messages
WHEN OLD.deleted_at IS NULL AND OLD.sent_at IS NOT NULL BEGIN
  UPDATE chat_rooms SET visible_sent_at=(
    SELECT max(sent_at) FROM chat_messages WHERE room_id=OLD.room_id AND deleted_at IS NULL
  ) WHERE id=OLD.room_id AND visible_sent_at=OLD.sent_at;
END;

CREATE TRIGGER chat_visible_update AFTER UPDATE OF room_id,sent_at,deleted_at ON chat_messages BEGIN
  UPDATE chat_rooms SET visible_sent_at=(
    SELECT max(sent_at) FROM chat_messages WHERE room_id=OLD.room_id AND deleted_at IS NULL
  ) WHERE id=OLD.room_id AND OLD.deleted_at IS NULL AND visible_sent_at=OLD.sent_at;
  UPDATE chat_rooms SET visible_sent_at=NEW.sent_at WHERE id=NEW.room_id
    AND NEW.deleted_at IS NULL AND NEW.sent_at IS NOT NULL
    AND (visible_sent_at IS NULL OR visible_sent_at<NEW.sent_at);
END;

CREATE INDEX chat_notifications_due ON chat_notifications(completed_at,next_attempt_at,lease_until)
WHERE completed_at IS NULL AND attempts<10;

create index chat_operations_rate ON chat_operations(actor_uid,created_at);

CREATE TRIGGER chat_import_immutable BEFORE UPDATE ON chat_import_records
WHEN OLD.source_hash<>NEW.source_hash
BEGIN SELECT RAISE(ABORT,'legacy_source_changed'); END;

CREATE TRIGGER chat_message_delete AFTER DELETE ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',OLD.id);
END;

CREATE TRIGGER chat_message_insert AFTER INSERT ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',NEW.id);
END;

CREATE TRIGGER chat_message_update AFTER UPDATE ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',NEW.id);
END;

CREATE TRIGGER admin_chat_notification AFTER INSERT ON chat_messages
WHEN NEW.sender_kind='installation' AND NEW.legacy_key IS NULL AND NEW.deleted_at IS NULL BEGIN
  INSERT INTO chat_notifications(message_id,installation_id,owner_uid)
  SELECT NEW.id,d.installation_id,d.user_uid FROM user_devices d
  JOIN user_permissions p ON p.user_uid=d.user_uid AND p.permission='chat:view_all'
  JOIN users u ON u.firebase_uid=d.user_uid AND u.state='active'
  WHERE d.app='admin';
END;

create trigger chat_reply_notification AFTER INSERT ON chat_messages
WHEN NEW.sender_kind='admin' AND NEW.legacy_key IS NULL BEGIN
  INSERT INTO chat_notifications(message_id,installation_id,owner_uid)
  SELECT NEW.id,d.installation_id,d.user_uid FROM user_devices d
  JOIN chat_rooms r ON r.owner_uid=d.user_uid WHERE r.id=NEW.room_id AND d.app='mymada';
END;

CREATE TRIGGER chat_room_insert AFTER INSERT ON chat_rooms BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_rooms',NEW.id);
END;

CREATE TRIGGER chat_room_update AFTER UPDATE OF id,owner_uid,name,created_at,last_sent_at,seen_by_admin,legacy_hash,claimed_at ON chat_rooms BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_rooms',NEW.id);
END;
