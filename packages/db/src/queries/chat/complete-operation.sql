UPDATE chat_operations SET result='accepted'
WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending';
