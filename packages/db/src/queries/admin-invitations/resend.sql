UPDATE admin_invitations SET token_verifier=:verifier,expires_at=:expires,revision=:op,inviter_auth_time=:authTime
WHERE id=:id AND revision=:previous AND accepted_at IS NULL AND revoked_at IS NULL
  AND EXISTS (SELECT 1 FROM users WHERE firebase_uid=inviter_uid AND state='active')
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=inviter_uid AND permission='admin_permissions:view')
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=inviter_uid AND permission='admin_permissions:invite')
  AND NOT EXISTS (SELECT 1 FROM json_each(admin_invitations.permissions) g WHERE NOT EXISTS
    (SELECT 1 FROM user_permissions WHERE user_uid=inviter_uid AND permission=g.value))
  AND EXISTS (SELECT 1 FROM invitation_emails WHERE request_id=admin_invitations.id AND resend_count<3
    AND lease_until<=:now AND queued_at<=:cutoff)
  AND NOT EXISTS (SELECT 1 FROM invitation_operations WHERE invitation_id=:id AND id=:op)
RETURNING id;
