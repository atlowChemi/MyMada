UPDATE chat_notifications SET lease_until=0,completed_at=:completed,outcome=:outcome,next_attempt_at=:next
WHERE message_id=:message_id AND installation_id=:installation_id AND lease_id=:lease
RETURNING message_id;
