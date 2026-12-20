DELETE FROM users WHERE state='pending'
  AND id=(SELECT source_id FROM user_identity_audit WHERE revision=:revision)
  AND id<>(SELECT target_id FROM user_identity_audit WHERE revision=:revision);
