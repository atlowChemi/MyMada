UPDATE activation_notifications SET lease_id=:lease,lease_until=:until,attempts=attempts+1
WHERE request_id=:id AND installation_id=:installation AND completed_at IS NULL
  AND attempts<10 AND next_attempt_at<=:now AND lease_until<=:now
  AND EXISTS (SELECT 1 FROM activation_emails WHERE request_id=:id AND sent_at IS NOT NULL)
  AND EXISTS (SELECT 1 FROM access_requests WHERE id=:id AND activated_at IS NULL AND expires_at>:now)
RETURNING attempts;
