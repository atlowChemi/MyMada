SELECT id,'published' AS public_scope,name,definition,current_revision_id
FROM dictionary_terms WHERE id=:id;
