INSERT INTO dictionary_terms(id,name,definition,current_revision_id)
VALUES(:term_id,:name,:definition,:revision_id)
ON CONFLICT(id) DO UPDATE SET
  name=excluded.name,definition=excluded.definition,current_revision_id=excluded.current_revision_id
WHERE :base_revision_id::nullable(text) IS NOT NULL
  AND dictionary_terms.retired_operation_id IS NULL
  AND dictionary_terms.current_revision_id=:base_revision_id::nullable(text);
