drop index activation_email_due;
drop index invitation_email_expiry;
CREATE INDEX activation_email_expiry ON activation_emails(first_attempt_at,lease_until)
WHERE sent_at IS NULL AND last_error IS NOT 'retry_window_elapsed';
CREATE INDEX activation_email_retry ON activation_emails(sent_at,next_attempt_at,created_at)
WHERE sent_at IS NULL AND last_error IS NOT 'retry_window_elapsed';
CREATE INDEX invitation_email_retry ON invitation_emails(sent_at,next_attempt_at,created_at)
WHERE sent_at IS NULL AND last_error IS NOT 'retry_window_elapsed';
CREATE INDEX invitation_retry_expiry ON invitation_emails(first_attempt_at,lease_until)
WHERE sent_at IS NULL AND last_error IS NOT 'retry_window_elapsed';
