INSERT INTO dictionary_terms(id,name,definition,current_revision_id)
SELECT term_id,name,definition,id FROM dictionary_revisions WHERE id=:id AND EXISTS (
  SELECT 1 FROM dictionary_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
)
ON CONFLICT(id) DO UPDATE SET name=excluded.name,definition=excluded.definition,current_revision_id=excluded.current_revision_id;
