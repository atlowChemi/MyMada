INSERT INTO user_permissions(user_uid,permission)
SELECT :uid,:permission WHERE EXISTS (SELECT 1 FROM users WHERE firebase_uid=:uid AND name=:name AND email=:email)
ON CONFLICT(user_uid,permission) DO NOTHING;
