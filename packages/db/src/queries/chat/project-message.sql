SELECT id,room_id,text,sender_kind,sender_uid,sent_at,legacy_sender
FROM chat_messages WHERE id=:id AND deleted_at IS NULL;
