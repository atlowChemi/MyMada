SELECT id,name,definition,version,updated_at FROM dictionary_suggestions INDEXED BY dictionary_suggestions_term
WHERE term_id=:id AND status='pending' AND id>:after AND EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:uid AND permission='dictionary:view'
)
ORDER BY id LIMIT 16;
