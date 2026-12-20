UPDATE users SET name=:name WHERE firebase_uid=:uid AND name IS NULL
AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=users.firebase_uid
  AND permission IN (SELECT value FROM json_each(:admins)));
