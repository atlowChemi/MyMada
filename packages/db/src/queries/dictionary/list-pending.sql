SELECT id,term_id,name,definition,version,updated_at FROM dictionary_suggestions
WHERE owner_id=:uid AND status='pending' AND id>:after
  AND (:term_id::nullable(text) IS NULL OR term_id=:term_id::nullable(text))
ORDER BY id LIMIT 101;
