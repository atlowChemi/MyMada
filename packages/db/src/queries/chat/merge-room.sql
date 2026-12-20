UPDATE chat_rooms SET name=coalesce(name,(SELECT name FROM chat_rooms WHERE legacy_hash=:legacy)),
  last_sent_at=nullif(max(coalesce(last_sent_at,-1),coalesce((SELECT last_sent_at FROM chat_rooms WHERE legacy_hash=:legacy),-1)),-1),
  seen_by_admin=coalesce(seen_by_admin,(SELECT seen_by_admin FROM chat_rooms WHERE legacy_hash=:legacy))
WHERE id=:room AND EXISTS (
  SELECT 1 FROM chat_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
);
