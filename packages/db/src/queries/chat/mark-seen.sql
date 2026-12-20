UPDATE chat_rooms SET seen_by_admin=1 WHERE id=:room AND EXISTS (
  SELECT 1 FROM chat_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
);
