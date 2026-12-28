UPDATE activation_emails SET lease_until=0,last_error=:error,next_attempt_at=:next
WHERE request_id=:id AND lease_id=:lease AND resend_count=:generation AND sent_at IS NULL
AND EXISTS (SELECT 1 FROM access_requests WHERE id=:id AND status='approved' AND activated_at IS NULL)
RETURNING first_attempt_at;
