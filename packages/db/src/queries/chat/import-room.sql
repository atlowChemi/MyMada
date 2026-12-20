INSERT INTO chat_rooms(id,name,created_at,last_sent_at,seen_by_admin,legacy_hash)
SELECT :id,:name,:now,:lastSent,:seen,:legacyHash WHERE NOT EXISTS (
  SELECT 1 FROM chat_import_records WHERE id=:id
);
