UPDATE users SET permissions_revision=:revision
WHERE firebase_uid=:target AND permissions_revision=:previous AND firebase_uid<>:actor
  AND NOT EXISTS (
    SELECT 1 FROM json_each(:required) AS requested WHERE NOT EXISTS (
      SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
      WHERE user_uid=:actor AND permission=requested.value
    )
  )
RETURNING permissions_revision;
