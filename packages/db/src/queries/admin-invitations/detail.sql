SELECT i.id,i.email,i.inviter_uid,i.permissions,i.expires_at,
  e.sent_at,e.last_error,e.resend_count,
  CASE WHEN i.revoked_at IS NOT NULL THEN 'revoked' WHEN i.accepted_at IS NOT NULL THEN 'accepted'
    WHEN i.expires_at<=unixepoch('subsec')*1000 THEN 'expired' ELSE 'pending' END AS status
FROM admin_invitations i JOIN invitation_emails e ON e.request_id=i.id WHERE i.id=:id
AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=:actor AND permission='admin_permissions:view');
