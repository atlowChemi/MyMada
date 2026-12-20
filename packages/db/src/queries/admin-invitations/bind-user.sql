UPDATE users SET firebase_uid=:uid,state='active'
WHERE state='pending' AND id=(SELECT user_id FROM admin_invitations WHERE id=:id AND revision=:revision)
  AND NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=:uid);
