INSERT INTO dictionary_operations
(id,actor_uid,input_hash,result,suggestion_id,created_at)
SELECT :id,:uid,:hash,CASE
  WHEN NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=:uid AND state='active') THEN 'forbidden'
  WHEN EXISTS (SELECT 1 FROM dictionary_operations WHERE actor_uid=:uid AND created_at>:cutoff LIMIT 1 OFFSET 29) THEN 'rate_limited'
  WHEN :term_id::nullable(text) IS NOT NULL AND NOT EXISTS (SELECT 1 FROM dictionary_terms WHERE id=:term_id::nullable(text) AND retired_operation_id IS NULL) THEN 'term_not_found'
  WHEN :suggestion_id::nullable(text) IS NOT NULL AND NOT EXISTS (SELECT 1 FROM dictionary_suggestions
    WHERE id=:suggestion_id::nullable(text) AND owner_id=:uid AND term_id IS :term_id::nullable(text) AND status='pending') THEN 'suggestion_conflict'
  ELSE 'pending' END,
  coalesce(:suggestion_id::nullable(text),(SELECT id FROM dictionary_suggestions WHERE owner_id=:uid AND term_id=:term_id::nullable(text) AND status='pending'),:id),:now
ON CONFLICT DO NOTHING;
