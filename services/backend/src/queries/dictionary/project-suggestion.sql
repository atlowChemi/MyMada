SELECT id,owner_id,term_id,name,definition,version,updated_at
FROM dictionary_suggestions WHERE id=:id AND status='pending';
