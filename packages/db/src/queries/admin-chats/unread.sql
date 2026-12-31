SELECT (SELECT count(*) FROM chat_rooms WHERE claimed_at IS NULL AND seen_by_admin=0
  AND EXISTS (SELECT 1 FROM chat_messages WHERE room_id=chat_rooms.id AND deleted_at IS NULL)) AS unread,
  coalesce((SELECT seq FROM sqlite_sequence WHERE name='chat_sync_outbox'),0) AS revision
FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
WHERE user_uid=:uid AND permission='chat:view_all' LIMIT 1;
