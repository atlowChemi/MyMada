SELECT NOT EXISTS (
  SELECT 1 FROM json_each(:required) AS requested WHERE NOT EXISTS (
    SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_permissions.user_uid
    WHERE user_uid=:uid AND users.state='active' AND permission=requested.value
  )
) AS allowed;
