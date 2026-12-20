SELECT room_id FROM chat_messages WHERE id=:id AND deleted_at IS NULL;
