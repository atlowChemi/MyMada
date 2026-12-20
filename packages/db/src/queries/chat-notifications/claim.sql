UPDATE chat_notifications SET lease_id=:lease,lease_until=:until,attempts=attempts+1
WHERE message_id=:message_id AND installation_id=:installation_id AND completed_at IS NULL
  AND attempts<10 AND next_attempt_at<=:now AND lease_until<=:now RETURNING owner_uid,attempts;
