UPDATE invitation_emails INDEXED BY invitation_retry_expiry SET last_error='retry_window_elapsed'
WHERE sent_at IS NULL AND first_attempt_at<=:cutoff AND lease_until<=:now
  AND last_error IS NOT 'retry_window_elapsed';
