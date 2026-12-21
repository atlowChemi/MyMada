SELECT EXISTS (SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
    WHERE user_uid=:actor AND permission='admin_permissions:view') AS can_view,
  (SELECT directory_permissions FROM users WHERE firebase_uid=:actor) AS grants,
  (SELECT MIN(expires_at) FROM admin_invitations
    WHERE accepted_at IS NULL AND revoked_at IS NULL AND expires_at>:at) AS next_expiry;
