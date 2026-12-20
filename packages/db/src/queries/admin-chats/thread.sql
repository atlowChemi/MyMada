SELECT name,seen_by_admin,
  (SELECT name FROM users WHERE firebase_uid=:uid) AS viewer_name,
  coalesce((SELECT seq FROM sqlite_sequence WHERE name='chat_sync_outbox'),0) AS revision,
  EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=:uid AND permission='chat:reply') AS can_reply,
  EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=:uid AND permission='chat:delete') AS can_delete
FROM chat_rooms
WHERE id=:room AND claimed_at IS NULL AND EXISTS (
  SELECT 1 FROM user_permissions
  JOIN users ON users.firebase_uid=user_permissions.user_uid AND users.state='active'
  WHERE user_uid=:uid AND permission='chat:view_all'
);
