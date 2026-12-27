SELECT DISTINCT s.term_id, CASE WHEN s.term_id IS NULL THEN s.id END AS suggestion_id
FROM dictionary_sync_outbox o
JOIN dictionary_suggestions s ON s.id=o.row_id
WHERE o.seq BETWEEN :first AND :last AND o.table_name='dictionary_suggestions'
AND (s.status='pending' OR EXISTS (
  SELECT 1 FROM dictionary_suggestions WHERE term_id=s.term_id AND status='pending'
));
