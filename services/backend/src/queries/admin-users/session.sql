SELECT permission FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
WHERE user_uid=:uid AND permission IN (SELECT value FROM json_each(:admins)) ORDER BY permission;
