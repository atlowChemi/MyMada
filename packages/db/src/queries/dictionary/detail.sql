WITH entry AS (
  SELECT t.id,t.name,t.definition,t.current_revision_id,NULL AS version,
    o.created_at AS retired_at,NULL AS updated_at,
    (SELECT id FROM dictionary_suggestions WHERE owner_id=:uid AND term_id=t.id AND status='pending') AS own_id
  FROM dictionary_terms t LEFT JOIN dictionary_operations o ON o.id=t.retired_operation_id
  WHERE t.id=:id AND ((:source='term' AND t.retired_operation_id IS NULL)
    OR (:source='retired' AND t.retired_operation_id IS NOT NULL))
  UNION ALL
  SELECT id,name,definition,NULL,version,NULL,updated_at,CASE WHEN owner_id=:uid THEN id END
  FROM dictionary_suggestions
  WHERE :source='creation' AND id=:id AND term_id IS NULL AND status='pending'
)
SELECT entry.*,r.verdict,r.evaluated_at FROM entry
LEFT JOIN dictionary_ai_reviews r ON
  (r.term_id=entry.id AND :source='term') OR (r.suggestion_id=entry.id AND :source='creation')
WHERE EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:uid AND permission='dictionary:view'
) LIMIT 1;
