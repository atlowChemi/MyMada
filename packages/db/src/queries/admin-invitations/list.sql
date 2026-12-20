SELECT i.id,i.email,i.inviter_uid,i.permissions,i.expires_at,i.accepted_at,i.revoked_at,
  e.sent_at,e.last_error,e.resend_count,
  CASE WHEN i.revoked_at IS NOT NULL THEN 'revoked' WHEN i.accepted_at IS NOT NULL THEN 'accepted'
    WHEN i.expires_at<=unixepoch('subsec')*1000 THEN 'expired' ELSE 'pending' END AS status
FROM admin_invitations i JOIN invitation_emails e ON e.request_id=i.id
WHERE i.id>:after ORDER BY i.id LIMIT 51;
