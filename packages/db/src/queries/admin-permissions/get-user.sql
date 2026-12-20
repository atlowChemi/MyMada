SELECT firebase_uid AS uid, name, email, permissions_revision AS revision,
  (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=users.firebase_uid) AS permissions
FROM users WHERE firebase_uid=:target AND EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:actor AND permission='admin_permissions:view'
);
