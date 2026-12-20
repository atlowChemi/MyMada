SELECT id FROM chat_rooms WHERE id=:room AND claimed_at IS NULL AND EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:uid AND (permission='chat:view_all' OR (permission='chat:view' AND chat_rooms.owner_uid=:uid))
);
