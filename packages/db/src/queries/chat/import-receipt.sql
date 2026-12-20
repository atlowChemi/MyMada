INSERT INTO chat_import_records(id,source_hash) VALUES (:id,:hash)
ON CONFLICT(id) DO UPDATE SET source_hash=excluded.source_hash
WHERE source_hash<>excluded.source_hash;
