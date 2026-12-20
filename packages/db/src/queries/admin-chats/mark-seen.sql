UPDATE chat_rooms SET seen_by_admin=1
WHERE id=:room AND claimed_at IS NULL AND seen_by_admin IS NOT 1
  AND coalesce((SELECT seq FROM sqlite_sequence WHERE name='chat_sync_outbox'),0)=:revision::integer
  AND EXISTS (
    SELECT 1 FROM user_permissions
    JOIN users ON users.firebase_uid=user_permissions.user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='chat:view_all'
  )
RETURNING id;
