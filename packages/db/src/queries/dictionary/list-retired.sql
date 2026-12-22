SELECT t.id,t.name,t.definition,t.current_revision_id,o.created_at AS retired_at
FROM dictionary_terms t JOIN dictionary_operations o ON o.id=t.retired_operation_id
WHERE t.retired_operation_id IS NOT NULL AND t.id>:after AND EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:uid AND permission='dictionary:view'
)
ORDER BY t.id LIMIT 51;
