UPDATE activation_emails SET lease_until=0,last_error=:error,next_attempt_at=:next
WHERE request_id=:id AND lease_id=:lease AND sent_at IS NULL RETURNING first_attempt_at;
