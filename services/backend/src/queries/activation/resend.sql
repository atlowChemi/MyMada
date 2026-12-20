UPDATE activation_emails SET resend_count=resend_count+1, queued_at=:now, attempts=0,
  first_attempt_at=NULL, next_attempt_at=0, sent_at=NULL, provider_id=NULL, last_error=NULL
WHERE request_id=:id AND resend_count<3 AND lease_until<=:now
  AND queued_at<=:cutoff AND (sent_at IS NOT NULL OR last_error='retry_window_elapsed')
  AND EXISTS (SELECT 1 FROM access_requests WHERE id=request_id AND installation_uid=:uid
    AND status='approved' AND activated_at IS NULL AND expires_at>unixepoch('subsec')*1000)
  AND NOT EXISTS (SELECT 1 FROM activation_resends WHERE request_id=:id AND id=:retryId)
RETURNING request_id;
