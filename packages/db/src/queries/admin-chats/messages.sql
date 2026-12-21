SELECT id,text,sender_kind,sent_at,
  (SELECT name FROM users WHERE sender_kind='admin' AND firebase_uid=sender_uid) AS sender_name
FROM chat_messages
WHERE room_id=:room AND deleted_at IS NULL AND EXISTS (
  SELECT 1 FROM chat_rooms WHERE id=:room AND claimed_at IS NULL AND EXISTS (
    SELECT 1 FROM user_permissions
    JOIN users ON users.firebase_uid=user_permissions.user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='chat:view_all'
  )
)
AND coalesce(sent_at,-1)<=coalesce((
  SELECT coalesce(sent_at,-1) FROM chat_messages WHERE room_id=:room AND id=:before::nullable(text)
),9223372036854775807)
AND (:before::nullable(text) IS NULL OR (coalesce(sent_at,-1),id)<(
  SELECT coalesce(sent_at,-1),id FROM chat_messages WHERE room_id=:room AND id=:before::nullable(text)
))
ORDER BY coalesce(sent_at,-1) DESC,id DESC LIMIT 21;
