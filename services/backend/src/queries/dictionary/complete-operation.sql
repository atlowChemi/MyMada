UPDATE dictionary_operations SET result='accepted',revision_id=:revision_id
WHERE id=:id AND EXISTS (
  SELECT 1 FROM dictionary_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
);
