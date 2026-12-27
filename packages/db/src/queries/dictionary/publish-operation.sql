INSERT INTO dictionary_operations(id,actor_uid,input_hash,result,suggestion_id,created_at)
VALUES (:id,:uid,:hash,CASE
  WHEN NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=:uid AND state='active')
    OR (SELECT count(*) FROM user_permissions WHERE user_uid=:uid AND permission IN ('dictionary:view','dictionary:approve'))<>2 THEN 'forbidden'
  WHEN EXISTS (SELECT 1 FROM dictionary_operations WHERE actor_uid=:uid AND created_at>:cutoff LIMIT 1 OFFSET 29) THEN 'rate_limited'
  WHEN :suggestion_id::nullable(text) IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM dictionary_suggestions WHERE id=:suggestion_id::nullable(text) AND status='pending'
      AND version=:suggestion_version::nullable(text) AND term_id IS :term_id::nullable(text)
  ) THEN 'suggestion_conflict'
  WHEN :term_id::nullable(text) IS NULL AND EXISTS (SELECT 1 FROM dictionary_terms WHERE id=:id) THEN 'revision_conflict'
  WHEN :term_id::nullable(text) IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM dictionary_terms WHERE id=:term_id::nullable(text) AND retired_operation_id IS NULL
      AND current_revision_id=:current_revision_id::nullable(text)
  ) THEN 'revision_conflict'
  ELSE 'pending' END,:suggestion_id::nullable(text),:now) ON CONFLICT DO NOTHING;
