SELECT id,room_id,text,sender_kind,sender_uid,sent_at,legacy_sender FROM chat_messages
WHERE room_id=:room AND deleted_at IS NULL AND coalesce(sent_at,-1)>=:time
AND (coalesce(sent_at,-1),id)>(:time,:after)
AND EXISTS (
  SELECT 1 FROM chat_rooms WHERE id=:room AND claimed_at IS NULL AND EXISTS (
    SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
    WHERE user_uid=:uid AND (permission='chat:view_all' OR (permission='chat:view' AND chat_rooms.owner_uid=:uid))
  )
) ORDER BY coalesce(sent_at,-1),id LIMIT 51;
