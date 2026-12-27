UPDATE invitation_emails SET lease_until=0,last_error=:error,next_attempt_at=:next
WHERE request_id=:id AND lease_id=:lease AND resend_count=:generation AND sent_at IS NULL
AND EXISTS (SELECT 1 FROM admin_invitations WHERE id=:id AND accepted_at IS NULL AND revoked_at IS NULL)
RETURNING first_attempt_at;
