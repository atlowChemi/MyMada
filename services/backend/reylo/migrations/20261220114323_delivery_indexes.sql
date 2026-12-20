DROP INDEX chat_notifications_due;
CREATE INDEX activation_notifications_due ON activation_notifications(completed_at,next_attempt_at,lease_until)
WHERE completed_at IS NULL AND attempts<10;
CREATE INDEX chat_notifications_due ON chat_notifications(completed_at,next_attempt_at,lease_until)
WHERE completed_at IS NULL AND attempts<10;
CREATE INDEX invitation_email_expiry ON invitation_emails(first_attempt_at,lease_until)
WHERE sent_at IS NULL;
