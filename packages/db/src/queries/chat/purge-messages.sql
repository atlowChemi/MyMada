DELETE FROM chat_messages WHERE deleted_at<=:cutoff;
