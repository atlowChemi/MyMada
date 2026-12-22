SELECT id,name,definition,published_at FROM dictionary_revisions
WHERE term_id=:id AND (published_at,id)<(:time,:after) AND EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:uid AND permission='dictionary:view'
)
ORDER BY published_at DESC,id DESC LIMIT 16;
