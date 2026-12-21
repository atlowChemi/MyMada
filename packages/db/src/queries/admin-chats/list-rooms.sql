WITH rooms AS (
  SELECT r.id,r.name,r.created_at,r.seen_by_admin,m.sent_at AS last_sent_at,
    m.sender_kind AS last_sender,substr(m.text,1,240) AS preview,
    coalesce(r.visible_sent_at,r.last_sent_at,r.created_at) AS activity_at
  FROM chat_rooms r INDEXED BY chat_rooms_activity LEFT JOIN chat_messages m ON m.id=(
    SELECT id FROM chat_messages WHERE room_id=r.id AND deleted_at IS NULL
    ORDER BY sent_at DESC,id DESC LIMIT 1)
  WHERE r.claimed_at IS NULL
)
SELECT * FROM rooms WHERE
  (:search='' OR instr(lower(name),lower(:search))>0 OR EXISTS (
    SELECT 1 FROM chat_messages
    WHERE room_id=rooms.id AND deleted_at IS NULL AND instr(lower(text),lower(:search))>0
  )) AND
  (:filter='all' OR (:filter='waiting' AND last_sender='installation') OR
   (:filter='unread' AND seen_by_admin=0) OR (:filter='read' AND seen_by_admin=1))
  AND activity_at<=CASE WHEN :after::nullable(text) IS NULL THEN 9223372036854775807 ELSE :time END
  AND (:after::nullable(text) IS NULL OR (activity_at,id)<(:time,:after::nullable(text)))
  AND EXISTS (
    SELECT 1 FROM user_permissions
    JOIN users ON users.firebase_uid=user_permissions.user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='chat:view_all'
  )
ORDER BY activity_at DESC,id DESC LIMIT 51;
