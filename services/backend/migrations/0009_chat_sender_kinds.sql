-- Copy before dropping: unexpected historical senders fail the new CHECK and
-- abort the migration transaction, leaving the original history intact.
CREATE TABLE chat_messages_next (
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

INSERT INTO chat_messages_next
SELECT id,room_id,text,
  CASE WHEN sender_kind='legacy_unknown' AND legacy_sender='admin' THEN 'admin' ELSE sender_kind END,
  sender_uid,sent_at,legacy_sender,legacy_key,deleted_at,deleted_by
FROM chat_messages;

-- Existing replicas need corrected projections, including tombstones for deleted
-- history. Keep the monotonically increasing outbox sequence and import receipts.
INSERT INTO chat_sync_outbox(table_name,row_id)
SELECT 'chat_messages',id FROM chat_messages WHERE sender_kind='legacy_unknown';

DROP TABLE chat_messages;

ALTER TABLE chat_messages_next RENAME TO chat_messages;

CREATE INDEX chat_messages_room_time ON chat_messages(room_id,sent_at,id);

CREATE INDEX chat_messages_deleted ON chat_messages(deleted_at) WHERE deleted_at IS NOT NULL;

CREATE TRIGGER chat_message_insert AFTER INSERT ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',NEW.id);
END;

CREATE TRIGGER chat_message_update AFTER UPDATE ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',NEW.id);
END;

CREATE TRIGGER chat_message_delete AFTER DELETE ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',OLD.id);
END;

CREATE TRIGGER chat_reply_notification AFTER INSERT ON chat_messages
WHEN NEW.sender_kind='admin' AND NEW.legacy_key IS NULL BEGIN
  INSERT INTO chat_notifications(message_id,installation_id,owner_uid)
  SELECT NEW.id,d.installation_id,d.user_uid FROM user_devices d
  JOIN chat_rooms r ON r.owner_uid=d.user_uid WHERE r.id=NEW.room_id;
END;
