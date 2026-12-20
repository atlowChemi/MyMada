SELECT s.*,t.current_revision_id,t.name AS published_name,t.definition AS published_definition
FROM dictionary_suggestions s LEFT JOIN dictionary_terms t ON t.id=s.term_id
WHERE s.status='pending' AND s.id>:after AND EXISTS (
  SELECT 1 FROM user_permissions
  JOIN users ON users.firebase_uid=user_permissions.user_uid AND users.state='active'
  WHERE user_uid=:uid AND permission='dictionary:view'
)
ORDER BY s.id LIMIT 51;
