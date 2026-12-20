SELECT email,inviter_uid,inviter_auth_time,permissions,revision FROM admin_invitations
WHERE id=:id AND token_verifier=:verifier AND email=:email
  AND accepted_at IS NULL AND revoked_at IS NULL AND expires_at>unixepoch('subsec')*1000;
