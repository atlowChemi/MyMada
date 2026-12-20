UPDATE chat_messages SET deleted_at=:now,deleted_by=:uid WHERE room_id=:room AND deleted_at IS NULL AND EXISTS (
  SELECT 1 FROM chat_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
);
