SELECT coalesce((SELECT seq FROM sqlite_sequence WHERE name='chat_sync_outbox'),0) AS revision,
  EXISTS (
    SELECT 1 FROM user_permissions
    JOIN users ON users.firebase_uid=user_permissions.user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='chat:view_all'
  ) AS can_view;
