UPDATE invitation_emails SET last_error='retry_window_elapsed'
WHERE sent_at IS NULL AND first_attempt_at<=:cutoff AND lease_until<=:now;
