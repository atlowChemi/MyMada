UPDATE chat_messages SET room_id=:room WHERE room_id=(SELECT id FROM chat_rooms WHERE legacy_hash=:legacy)
AND EXISTS (
  SELECT 1 FROM chat_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
);
