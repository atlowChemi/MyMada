INSERT INTO dictionary_operations(id,actor_uid,input_hash,result,created_at)
VALUES (:id,:uid,:hash,CASE
  WHEN NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=:uid AND state='active')
    OR (SELECT count(*) FROM user_permissions WHERE user_uid=:uid AND permission IN ('dictionary:view','dictionary:approve'))<>2 THEN 'forbidden'
  WHEN EXISTS (SELECT 1 FROM dictionary_operations WHERE actor_uid=:uid AND created_at>:cutoff LIMIT 1 OFFSET 29) THEN 'rate_limited'
  WHEN NOT EXISTS (SELECT 1 FROM dictionary_terms WHERE id=:term_id AND retired_operation_id IS NULL
    AND current_revision_id=:current_revision_id) THEN 'revision_conflict'
  ELSE 'pending' END,:now) ON CONFLICT DO NOTHING;
