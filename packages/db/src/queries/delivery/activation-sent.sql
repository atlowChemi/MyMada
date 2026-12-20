UPDATE activation_emails SET sent_at=:sent,provider_id=:provider,last_error=NULL,lease_until=0
WHERE request_id=:id AND lease_id=:lease;
