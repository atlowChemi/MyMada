-- AUTOINCREMENT survives outbox draining.
SELECT coalesce((SELECT seq FROM sqlite_sequence WHERE name='chat_sync_outbox'),0) AS revision;
