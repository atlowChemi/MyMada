INSERT INTO dictionary_revisions(id,term_id,name,definition,approved_by,published_at,suggestion_id)
SELECT :id,coalesce(term_id,:id),name,definition,:uid,:now,id FROM dictionary_suggestions
WHERE id=:suggestion_id AND EXISTS (
  SELECT 1 FROM dictionary_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
);
