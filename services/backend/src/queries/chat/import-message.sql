INSERT INTO chat_messages(id,room_id,text,sender_kind,sent_at,legacy_sender,legacy_key)
SELECT :id,:roomId,:text,:kind,:time,:sender,:key WHERE NOT EXISTS (
  SELECT 1 FROM chat_import_records WHERE id=:id
);
