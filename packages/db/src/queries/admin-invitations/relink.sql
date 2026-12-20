UPDATE admin_invitations SET user_id=(SELECT target_id FROM user_identity_audit WHERE revision=:revision)
WHERE user_id=(SELECT source_id FROM user_identity_audit WHERE revision=:revision)
  AND user_id<>(SELECT target_id FROM user_identity_audit WHERE revision=:revision);
