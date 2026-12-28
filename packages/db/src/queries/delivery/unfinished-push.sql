-- The last claim consumes the retry budget before the provider call. Never send it again.
SELECT lease_until FROM activation_notifications
WHERE :event='activation_approved' AND request_id=:id AND installation_id=:installation
  AND attempts=10 AND completed_at IS NULL AND lease_until>0
UNION ALL
SELECT lease_until FROM chat_notifications
WHERE :event='chat_message' AND message_id=:id AND installation_id=:installation
  AND attempts=10 AND completed_at IS NULL AND lease_until>0;
