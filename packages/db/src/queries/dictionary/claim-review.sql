INSERT INTO dictionary_ai_reviews(term_id,claim,claimed_at)
SELECT id,:claim,:now FROM dictionary_terms
WHERE id=:term AND retired_operation_id IS NULL
  AND EXISTS (SELECT 1 FROM dictionary_suggestions WHERE term_id=:term AND status='pending')
  AND NOT EXISTS (SELECT 1 FROM dictionary_suggestions WHERE term_id=:term AND status='pending' LIMIT 1 OFFSET 8)
  AND NOT EXISTS (SELECT 1 FROM dictionary_ai_budget WHERE singleton=1 AND day=:day AND attempts>=20)
ON CONFLICT(term_id) DO UPDATE SET claim=excluded.claim,claimed_at=excluded.claimed_at
WHERE verdict IS NULL AND claimed_at<=:expired::integer;
