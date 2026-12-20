drop trigger chat_reply_notification;
alter table user_devices add column app TEXT NOT NULL DEFAULT 'mymada' CHECK (app IN ('mymada','admin'));
create trigger admin_chat_notification AFTER INSERT ON chat_messages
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
