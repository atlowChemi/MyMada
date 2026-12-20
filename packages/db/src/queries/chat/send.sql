INSERT INTO chat_messages(id,room_id,text,sender_kind,sender_uid,sent_at)
SELECT :id,:room,:text,:sender,:uid,:now WHERE EXISTS (
  SELECT 1 FROM chat_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
) ON CONFLICT DO NOTHING;
