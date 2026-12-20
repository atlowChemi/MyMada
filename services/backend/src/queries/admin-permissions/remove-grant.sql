DELETE FROM user_permissions WHERE user_uid=:target AND permission=:grant
AND EXISTS (SELECT 1 FROM users WHERE firebase_uid=:target AND permissions_revision=:revision);
