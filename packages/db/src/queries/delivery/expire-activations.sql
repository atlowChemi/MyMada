UPDATE activation_emails SET last_error='retry_window_elapsed'
WHERE sent_at IS NULL AND first_attempt_at<=:cutoff AND lease_until<=:now
  AND request_id=:id AND resend_count=:generation
  AND EXISTS (SELECT 1 FROM access_requests WHERE id=:id AND status='approved' AND activated_at IS NULL)=:eligible
  AND last_error IS NOT 'retry_window_elapsed';
