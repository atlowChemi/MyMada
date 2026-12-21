drop trigger chat_room_update;
drop index access_requests_queue;
drop index chat_messages_room_time;
alter table chat_rooms add column visible_sent_at INTEGER;
create index access_requests_next_expiry ON access_requests(expires_at)
WHERE status='approved' AND activated_at IS NULL;
create index access_requests_status_history ON access_requests(status,coalesce(created_at,0) DESC,id DESC);
create index chat_messages_history ON chat_messages(room_id,deleted_at,coalesce(sent_at,-1),id);
create index chat_messages_latest ON chat_messages(room_id,sent_at,id) WHERE deleted_at IS NULL;
UPDATE chat_rooms SET visible_sent_at=(
  SELECT max(sent_at) FROM chat_messages INDEXED BY chat_messages_latest
  WHERE room_id=chat_rooms.id AND deleted_at IS NULL
);
create index chat_rooms_activity ON chat_rooms(coalesce(visible_sent_at,last_sent_at,created_at),id)
WHERE claimed_at IS NULL;
create index chat_rooms_unread ON chat_rooms(seen_by_admin) WHERE claimed_at IS NULL AND seen_by_admin=0;
create trigger chat_room_update AFTER UPDATE OF id,owner_uid,name,created_at,last_sent_at,seen_by_admin,legacy_hash,claimed_at ON chat_rooms BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_rooms',NEW.id);
END;
CREATE TRIGGER chat_visible_delete AFTER DELETE ON chat_messages
WHEN OLD.deleted_at IS NULL AND OLD.sent_at IS NOT NULL BEGIN
  UPDATE chat_rooms SET visible_sent_at=(
    SELECT max(sent_at) FROM chat_messages WHERE room_id=OLD.room_id AND deleted_at IS NULL
  ) WHERE id=OLD.room_id AND visible_sent_at=OLD.sent_at;
END;
CREATE TRIGGER chat_visible_insert AFTER INSERT ON chat_messages
WHEN NEW.deleted_at IS NULL AND NEW.sent_at IS NOT NULL BEGIN
  UPDATE chat_rooms SET visible_sent_at=NEW.sent_at WHERE id=NEW.room_id
    AND (visible_sent_at IS NULL OR visible_sent_at<NEW.sent_at);
END;
CREATE TRIGGER chat_visible_update AFTER UPDATE OF room_id,sent_at,deleted_at ON chat_messages BEGIN
  UPDATE chat_rooms SET visible_sent_at=(
    SELECT max(sent_at) FROM chat_messages WHERE room_id=OLD.room_id AND deleted_at IS NULL
  ) WHERE id=OLD.room_id AND OLD.deleted_at IS NULL AND visible_sent_at=OLD.sent_at;
  UPDATE chat_rooms SET visible_sent_at=NEW.sent_at WHERE id=NEW.room_id
    AND NEW.deleted_at IS NULL AND NEW.sent_at IS NOT NULL
    AND (visible_sent_at IS NULL OR visible_sent_at<NEW.sent_at);
END;
