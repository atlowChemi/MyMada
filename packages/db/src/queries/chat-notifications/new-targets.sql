SELECT installation_id FROM chat_notifications
WHERE message_id=:messageId AND installation_id>:after AND attempts=0 AND completed_at IS NULL
ORDER BY installation_id LIMIT 100;
