-- Term insert/update triggers advance this sequence in the publishing transaction.
-- Only cache real cursors; arbitrary user input must not allocate KV entries.
SELECT generation FROM dictionary_page_generation WHERE id=1 AND
(:after='' OR EXISTS (SELECT 1 FROM dictionary_terms WHERE id=:after AND retired_operation_id IS NULL));
