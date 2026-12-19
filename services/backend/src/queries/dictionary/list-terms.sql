SELECT id,name,definition,current_revision_id FROM dictionary_terms
WHERE id>:after ORDER BY id LIMIT 101;
