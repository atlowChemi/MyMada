UPDATE chat_rooms SET claimed_at=:now WHERE legacy_hash=:legacy AND EXISTS (
  SELECT 1 FROM chat_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
);
