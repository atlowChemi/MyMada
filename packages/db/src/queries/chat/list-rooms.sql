SELECT id,name,created_at,last_sent_at,seen_by_admin FROM chat_rooms
WHERE id>:after AND claimed_at IS NULL AND EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:uid AND permission='chat:view_all'
) AND EXISTS (SELECT 1 FROM chat_messages WHERE room_id=chat_rooms.id AND deleted_at IS NULL)
ORDER BY id LIMIT 51;
