SELECT * FROM dictionary_revisions WHERE term_id=:term_id AND id>:after AND EXISTS (
  SELECT 1 FROM user_permissions
  JOIN users ON users.firebase_uid=user_permissions.user_uid AND users.state='active'
  WHERE user_uid=:uid AND permission='dictionary:view'
)
ORDER BY id LIMIT 51;
