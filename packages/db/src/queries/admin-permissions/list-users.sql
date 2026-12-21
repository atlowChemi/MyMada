SELECT firebase_uid AS uid, name, email, permissions_revision AS revision,
  directory_permissions AS permissions
FROM users INDEXED BY admin_directory
WHERE directory_permissions IS NOT NULL AND firebase_uid>:after AND EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:actor AND permission='admin_permissions:view'
)
ORDER BY firebase_uid LIMIT 51;
