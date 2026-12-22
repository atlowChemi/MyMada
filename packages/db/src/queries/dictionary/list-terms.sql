SELECT id,name,definition,current_revision_id FROM dictionary_terms
WHERE retired_operation_id IS NULL AND id>:after ORDER BY id LIMIT 101;
