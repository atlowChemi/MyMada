DELETE FROM chat_notifications WHERE message_id IN (SELECT id FROM chat_messages WHERE deleted_at<=:cutoff);
