SELECT m.room_id,m.sender_kind,d.fcm_token
FROM chat_messages m JOIN chat_rooms r ON m.room_id=r.id
JOIN user_devices d ON d.user_uid=:uid AND d.installation_id=:installation
WHERE m.id=:message AND m.deleted_at IS NULL AND (
  (m.sender_kind='admin' AND d.app='mymada' AND r.owner_uid=d.user_uid)
  OR (m.sender_kind='installation' AND d.app='admin' AND r.claimed_at IS NULL AND r.seen_by_admin=0
    AND EXISTS (
      SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
      WHERE user_uid=d.user_uid AND permission='chat:view_all'
    )
  )
);
