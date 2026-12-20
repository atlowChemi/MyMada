INSERT INTO chat_rooms(id,owner_uid,created_at)
SELECT :room,:uid,:now WHERE EXISTS (
  SELECT 1 FROM chat_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
) ON CONFLICT DO NOTHING;
