UPDATE admin_invitations SET revision=:revision
WHERE id=:id AND revision=:previous AND token_verifier=:verifier AND email=:email AND inviter_uid<>:uid
  AND accepted_at IS NULL AND revoked_at IS NULL AND expires_at>unixepoch('subsec')*1000
  AND EXISTS (SELECT 1 FROM users WHERE firebase_uid=inviter_uid AND state='active')
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=inviter_uid AND permission='admin_permissions:view')
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=inviter_uid AND permission='admin_permissions:invite')
  AND NOT EXISTS (SELECT 1 FROM json_each(admin_invitations.permissions) g WHERE NOT EXISTS
    (SELECT 1 FROM user_permissions WHERE user_uid=inviter_uid AND permission=g.value))
  AND EXISTS (SELECT 1 FROM users WHERE users.id=admin_invitations.user_id
    AND (state='pending' OR firebase_uid=:uid));
