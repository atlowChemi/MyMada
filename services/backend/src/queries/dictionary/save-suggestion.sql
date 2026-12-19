INSERT INTO dictionary_suggestions
(id,owner_id,term_id,name,definition,version,updated_at)
SELECT suggestion_id,:uid,:term_id,:name,:definition,:id,:now FROM dictionary_operations
WHERE id=:id AND EXISTS (
  SELECT 1 FROM dictionary_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
)
ON CONFLICT(id) DO UPDATE SET name=excluded.name,definition=excluded.definition,
  version=excluded.version,updated_at=excluded.updated_at
WHERE dictionary_suggestions.status='pending' AND dictionary_suggestions.owner_id=excluded.owner_id;
