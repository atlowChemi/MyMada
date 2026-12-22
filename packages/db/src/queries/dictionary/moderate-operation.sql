INSERT INTO dictionary_operations
(id,actor_uid,input_hash,result,suggestion_id,created_at)
VALUES (:id,:uid,:hash,CASE
  WHEN NOT EXISTS (SELECT 1 FROM user_permissions
    JOIN users ON users.firebase_uid=user_permissions.user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='dictionary:view')
    OR NOT EXISTS (SELECT 1 FROM user_permissions
    JOIN users ON users.firebase_uid=user_permissions.user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='dictionary:approve') THEN 'forbidden'
  WHEN EXISTS (SELECT 1 FROM dictionary_operations WHERE actor_uid=:uid AND created_at>:cutoff LIMIT 1 OFFSET 29) THEN 'rate_limited'
  WHEN NOT EXISTS (SELECT 1 FROM dictionary_suggestions WHERE id=:suggestion_id AND status='pending' AND version=:suggestion_version) THEN 'suggestion_conflict'
  WHEN CAST(:kind AS TEXT)='approve' AND NOT EXISTS (SELECT 1 FROM dictionary_suggestions s
    LEFT JOIN dictionary_terms t ON t.id=s.term_id WHERE s.id=:suggestion_id AND t.current_revision_id IS :current_revision_id::nullable(text)) THEN 'revision_conflict'
  ELSE 'pending' END,:suggestion_id,:now) ON CONFLICT DO NOTHING;
