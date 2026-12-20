UPDATE invitation_emails SET encrypted_payload=:payload,queued_at=:now,resend_count=resend_count+1,
  attempts=0,first_attempt_at=NULL,next_attempt_at=0,lease_until=0,lease_id=NULL,sent_at=NULL,provider_id=NULL,last_error=NULL
WHERE request_id=:id AND changes()=1;
