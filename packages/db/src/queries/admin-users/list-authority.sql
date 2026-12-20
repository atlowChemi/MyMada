SELECT EXISTS (SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
    WHERE user_uid=:actor AND permission='admin_permissions:view') AS can_view,
  (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=:actor) AS grants,
  (SELECT MIN(expires_at) FROM admin_invitations
    WHERE accepted_at IS NULL AND revoked_at IS NULL AND expires_at>:at) AS next_expiry;
