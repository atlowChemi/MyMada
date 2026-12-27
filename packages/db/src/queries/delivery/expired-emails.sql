SELECT * FROM (
  SELECT 'invitation' AS event,request_id,resend_count,attempts,
    EXISTS (SELECT 1 FROM admin_invitations WHERE id=request_id AND accepted_at IS NULL AND revoked_at IS NULL) AS eligible
  FROM invitation_emails INDEXED BY invitation_retry_expiry
  WHERE sent_at IS NULL AND first_attempt_at<=:cutoff AND lease_until<=:now
    AND last_error IS NOT 'retry_window_elapsed' LIMIT 10
)
UNION ALL SELECT * FROM (
  SELECT 'activation' AS event,request_id,resend_count,attempts,
    EXISTS (SELECT 1 FROM access_requests WHERE id=request_id AND status='approved' AND activated_at IS NULL) AS eligible
  FROM activation_emails INDEXED BY activation_email_expiry
  WHERE sent_at IS NULL AND first_attempt_at<=:cutoff AND lease_until<=:now
    AND last_error IS NOT 'retry_window_elapsed' LIMIT 10
);
