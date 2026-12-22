SELECT message_id,installation_id FROM chat_notifications
WHERE completed_at IS NULL AND attempts<10 AND next_attempt_at<=:now AND lease_until<=:now
ORDER BY next_attempt_at LIMIT 100;
