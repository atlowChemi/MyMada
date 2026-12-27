INSERT INTO dictionary_ai_reviews(term_id,suggestion_id,claim,claimed_at)
SELECT id,NULL,:claim,:now FROM dictionary_terms
WHERE id=:term::nullable(text) AND retired_operation_id IS NULL
  AND EXISTS (SELECT 1 FROM dictionary_suggestions WHERE term_id=:term::nullable(text) AND status='pending')
  AND NOT EXISTS (SELECT 1 FROM dictionary_suggestions WHERE term_id=:term::nullable(text) AND status='pending' LIMIT 1 OFFSET 8)
UNION ALL
SELECT NULL,id,:claim,:now FROM dictionary_suggestions
WHERE id=:suggestion::nullable(text) AND term_id IS NULL AND status='pending'
ON CONFLICT DO UPDATE SET claim=excluded.claim,claimed_at=excluded.claimed_at
WHERE verdict IS NULL AND claimed_at<=:expired::integer;
