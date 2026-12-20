INSERT INTO user_permissions(user_uid,permission)
SELECT :target,:grant WHERE EXISTS (SELECT 1 FROM users WHERE firebase_uid=:target AND permissions_revision=:revision);
