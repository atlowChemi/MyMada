INSERT INTO dictionary_revisions(id,term_id,name,definition,approved_by,published_at,suggestion_id)
SELECT id,coalesce(:term_id::nullable(text),id),:name,:definition,actor_uid,created_at,suggestion_id
FROM dictionary_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending';
