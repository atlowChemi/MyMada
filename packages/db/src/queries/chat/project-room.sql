SELECT id,name,created_at,last_sent_at,seen_by_admin FROM chat_rooms WHERE id=:id AND claimed_at IS NULL;
