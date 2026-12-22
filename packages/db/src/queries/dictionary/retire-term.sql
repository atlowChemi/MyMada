UPDATE dictionary_terms SET retired_operation_id=:id WHERE id=:term_id AND EXISTS (
  SELECT 1 FROM dictionary_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
);
