-- Term insert/update triggers advance this sequence in the publishing transaction.
-- Only cache real cursors; arbitrary user input must not allocate KV entries.
SELECT coalesce((SELECT seq FROM sqlite_sequence WHERE name='dictionary_sync_outbox'),0) AS generation
WHERE :after='' OR EXISTS (SELECT 1 FROM dictionary_terms WHERE id=:after AND retired_operation_id IS NULL);
